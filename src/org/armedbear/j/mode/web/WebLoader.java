/*
 * WebLoader.java
 *
 * Copyright (C) 1998-2005 Peter Graves
 * Copyright (C) 2012-2026 Kevin Krouse
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 2
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */

package org.armedbear.j.mode.web;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.Reader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.armedbear.j.Debug;
import org.armedbear.j.Display;
import org.armedbear.j.Editor;
import org.armedbear.j.EncodingDetector;
import org.armedbear.j.File;
import org.armedbear.j.ImageLink;
import org.armedbear.j.Line;
import org.armedbear.j.LineSegment;
import org.armedbear.j.LineSegmentList;
import org.armedbear.j.LineSequence;
import org.armedbear.j.Link;
import org.armedbear.j.Log;
import org.armedbear.j.Property;
import org.armedbear.j.UIScale;
import org.armedbear.j.mode.html.HtmlLineSegment;
import org.armedbear.j.util.Tuple2;
import org.armedbear.j.util.Utilities;

public final class WebLoader implements WebConstants {
    private PushbackReader reader;
    private final StringBuilder textBuffer = new StringBuilder();
    private final Deque<String> indentStack = new ArrayDeque<>();
    // The number of the next item of each <ol> the text is in, innermost first.
    private final Deque<Integer> itemNumbers = new ArrayDeque<>();

    // What was current when a table started: the table around it, the
    // indent level the cells' indents counted from, and whether the table
    // is in a header cell.
    private record Enclosing(Table table, int baseIndentLevel, boolean headerCell) {}

    private final Deque<Enclosing> tableStack = new ArrayDeque<>();
    // The table being gathered: its lines go into its cells, and it is laid
    // out when it ends.
    private Table currentTable;
    // The indent level where the table started; its cells' indents count from it.
    private int baseIndentLevel;
    // Where the outermost table started.
    private int tableOffset;
    // The refs on the line being gathered into a table cell, by column.
    private final List<Table.Anchor> cellAnchors = new ArrayList<>();
    private int sourceOffset;
    private int offset;
    private final int maxChars = 80;
    private LineSegmentList segments;
    private LineSequence lines;
    private final Map<String, Integer> refs = new HashMap<>();
    private int indentLevel;
    private File file;
    private boolean showImages;
    // Bytes at the start that are not text: a UTF-8 byte order mark.
    private int byteOrderMarkSkip;

    public WebLoader(File file) {
        this.file = file;
        if (Editor.preferences().getBooleanProperty(Property.DETECT_ENCODING)) {
            // An encoding remembered from a last load is a guess, not an
            // order: the bytes get to overrule it again.
            if (file.getEncoding() != null && file.getEncodingGuessed())
                file.setEncoding(null);
            if (file.getEncoding() == null)
                detectEncoding();
        }
        Debug.assertTrue(file.isLocal());
    }

    // What the first bytes say, as everywhere else: a page that is
    // well-formed UTF-8 is UTF-8 whatever it declares; a declared charset
    // decides for a page that is all ASCII so far. What is found is a
    // guess, not an order.
    private void detectEncoding() {
        try (InputStream in = file.getInputStream()) {
            final byte[] bytes = in.readNBytes(EncodingDetector.SNIFF_LENGTH);
            final EncodingDetector.Result detected = EncodingDetector.detect(bytes, bytes.length, file.getName());
            byteOrderMarkSkip = detected.skip;
            if (detected.encoding != null) {
                file.setEncoding(detected.encoding, true);
                return;
            }
            // All ASCII so far: as in the text buffer, the first bytes
            // that are not ASCII decide. Read on and classify what is there.
            final byte[] rest = in.readAllBytes();
            final String found = EncodingDetector.classify(rest, 0, rest.length, false);
            if (found != null)
                file.setEncoding(found, true);
        }
        catch (IOException e) {
            Log.error(e);
        }
    }

    public WebLoader(Reader reader) {
        this.reader = new PushbackReader(new BufferedReader(reader));
    }

    // Widen table columns to fit the images WebImages will draw in them.
    public void setShowImages(boolean showImages) {
        this.showImages = showImages;
    }

    public final Map<String, Integer> getRefs() {
        return refs;
    }

    public LineSequence load() {
        try {
            loadInternal();
        }
        catch (EncodingChangeException e) {
            Log.debug("encoding change!");
            Log.debug("new encoding = |" + e.getNewEncoding() + "|");
            file.setEncoding(e.getNewEncoding(), true);
            reader = null;
            try {
                loadInternal();
            }
            catch (EncodingChangeException ex) {
                Log.error(ex);
            }
        }
        // Handle zero length files.
        if (lines.getFirstLine() == null)
            lines.appendLine(new WebLine(sourceOffset));
        return lines;
    }

    private void loadInternal() throws EncodingChangeException {
        if (reader == null) {
            Debug.assertTrue(file != null);
            String encoding = file.getEncoding();
            if (encoding == null)
                encoding = Editor.preferences().getStringProperty(Property.DEFAULT_ENCODING);
            try {
                InputStream inputStream = file.getInputStream();
                if (byteOrderMarkSkip > 0)
                    // Bytes, not characters: the mark is 3 bytes that
                    // decode to 1 character.
                    inputStream.skipNBytes(byteOrderMarkSkip);
                reader = new PushbackReader(new BufferedReader(new InputStreamReader(inputStream, encoding)));
            }
            catch (IOException e) {
                Log.error(e);
                return;
            }
        }
        lines = new LineSequence();
        sourceOffset = 0;
        tableStack.clear();
        currentTable = null;
        baseIndentLevel = 0;
        cellAnchors.clear();
        headerCell = false;
        try {
            int c;
            while ((c = reader.read()) >= 0) {
                // Line separator always counts as 1 char, so count '\n' but
                // not '\r'.
                if (c != '\r')
                    ++sourceOffset;
                switch (c) {
                    case '<':
                        processMarkup();
                        break;
                    case '&':
                        processEntity();
                        break;
                    default:
                        doChar((char) c);
                        break;
                }
            }
            flushLine();
            // A table the page never ended ends with it.
            while (currentTable != null)
                endTable();
        }
        catch (IOException e) {
            Log.error(e);
        }
    }

    private boolean bold;
    private boolean strong;
    private boolean italic;
    private boolean emphasis;
    private boolean heading;
    // In a <th>: bold, as a browser draws it.
    private boolean headerCell;
    private boolean h1;
    private boolean center;
    private boolean preformatted;
    private boolean whitespace;
    // How deep in <code>, <tt>, <kbd> and <samp>.
    private int code;
    private Link link;

    private final boolean centered() {
        return center || h1;
    }

    private void processMarkup() throws EncodingChangeException {
        final String tag = gatherTag();
        if (tag.length() < 3) {
            doText(tag);
            return;
        }
        char c = tag.charAt(1);
        if (c == '/') {
            if (!Character.isLetter(tag.charAt(2))) {
                doText(tag);
                return;
            }
        } else {
            if (c == '!') {
                // We only care about comments.
                if (tag.equals("<!--"))
                    skipComment();
                return;
            }
            if (c == '?') {
                // Ignore XML declaration, processing instructions.
                return;
            }
            if (!Character.isLetter(c)) {
                doText(tag);
                return;
            }
        }
        final String tagName = Utilities.getTagName(tag).toLowerCase(Locale.ROOT).intern();
        // HTML5 pages, javadoc's among them, mark their targets with id on any element.
        if (c != '/' && tag.contains("id=")) {
            final String id = getAttribute(tag, "id");
            if (id != null) {
                flushSegment();
                addRef(id, offset);
            }
        }

        // Unsupported tags.
        if (tagName == "applet") {
            skipTag("/applet");
            return;
        }
        if (tagName == "form") {
            flushLine();
            textBuffer.append("[Form]");
            flushSegment(null, FORMAT_DISABLED);
            flushLine();
            return;
        }
        if (tagName == "/form") {
            flushLine();
            textBuffer.append("[End Form]");
            flushSegment(null, FORMAT_DISABLED);
            newLine();
            return;
        }
        if (tagName == "input") {
            List<Tuple2<String, String>> attributes = getAttributes(tag);
            String type = getAttribute(attributes, "type");
            if (type != null) {
                if (type.equalsIgnoreCase("submit")) {
                    flushSegment();
                    String value = getAttribute(attributes, "value");
                    if (value == null)
                        value = "Submit"; // Default label.
                    textBuffer.append('[');
                    textBuffer.append(value);
                    textBuffer.append(']');
                    flushSegment(null, FORMAT_DISABLED);
                } else if (type.equalsIgnoreCase("image")) {
                    flushSegment();
                    textBuffer.append("[Image]");
                    flushSegment(null, FORMAT_DISABLED);
                }
            }
            return;
        }
        if (tagName == "object") {
            skipTag("/object");
            return;
        }
        if (tagName == "xml") {
            skipTag("/xml");
            return;
        }
        if (tagName == "script") {
            skipScript();
            return;
        }

        if (tagName == "title") {
            processTitle();
            return;
        }
        if (tagName == "b") {
            flushSegment();
            if (bold) {
                // Two <b>'s in a row. This one is probably a typo for </b>.
                bold = false;
            } else {
                bold = true;
            }
            return;
        }
        if (tagName == "/b") {
            flushSegment();
            bold = false;
            return;
        }
        if (tagName == "strong") {
            flushSegment();
            strong = true;
            return;
        }
        if (tagName == "/strong") {
            flushSegment();
            strong = false;
            return;
        }
        if (tagName == "i") {
            flushSegment();
            italic = true;
            return;
        }
        if (tagName == "/i") {
            flushSegment();
            italic = false;
            return;
        }
        if (tagName == "em") {
            flushSegment();
            emphasis = true;
            return;
        }
        if (tagName == "/em") {
            flushSegment();
            emphasis = false;
            return;
        }
        if (tagName == "code" || tagName == "tt" || tagName == "kbd" || tagName == "samp") {
            flushSegment();
            code++;
            return;
        }
        if (tagName == "/code" || tagName == "/tt" || tagName == "/kbd" || tagName == "/samp") {
            flushSegment();
            code = Math.max(0, code - 1);
            return;
        }
        if (tagName == "q" || tagName == "/q") {
            // Indent if we're at the beginning of the line.
            maybeIndent();
            textBuffer.append('"');
            return;
        }
        if (tagName == "a") {
            if (link != null)
                // The last <a> tag was never terminated. This is probably a typo for </a>.
                processEndAnchor();
            else
                processAnchor(tag);
            return;
        }
        if (tagName == "/a") {
            processEndAnchor();
            return;
        }
        if (tagName == "h1") {
            newLine();
            heading = true;
            h1 = true;
            return;
        }
        if (tagName == "/h1") {
            newLine();
            heading = false;
            h1 = false;
            return;
        }
        if (tagName == "h2" || tagName == "h3" || tagName == "h4" || tagName == "h5" || tagName == "h6") {
            newLine();
            heading = true;
            return;
        }
        if (tagName == "/h2" || tagName == "/h3" || tagName == "/h4" || tagName == "/h5" || tagName == "/h6") {
            newLine();
            heading = false;
            return;
        }
        if (tagName == "br") {
            // Forced line break. If there's no text to flush, append a blank
            // line.
            if (!flushLine())
                appendLine(null);
            return;
        }
        if (tagName == "div") {
            flushLine();
            return;
        }
        if (tagName == "/div") {
            flushLine();
            return;
        }
        if (tagName == "p") {
            newLine();
            return;
        }
        if (tagName == "pre") {
            flushLine();
            preformatted = true;
            return;
        }
        if (tagName == "/pre") {
            newLine();
            preformatted = false;
            return;
        }
        if (tagName == "blockquote") {
            newLine();
            indentStack.push("blockquote");
            ++indentLevel;
            return;
        }
        if (tagName == "/blockquote") {
            newLine();
            if (!indentStack.isEmpty()) {
                String s = indentStack.pop();
                --indentLevel;
                if (!s.equals("blockquote"))
                    Log.error("**** /blockquote: stack imbalance");
            }
            return;
        }
        // Definition list.
        if (tagName == "dl") {
            newLine();
            indentStack.push("dl");
            return;
        }
        // Never omitted.
        if (tagName == "/dl") {
            newLine();
            // Handle unbalanced <dt> and/or <dd> tags.
            while (!indentStack.isEmpty()) {
                String s = indentStack.peek();
                if (s.equals("dd")) {
                    indentStack.pop();
                    --indentLevel;
                } else if (s.equals("dl")) {
                    indentStack.pop();
                    break;
                } else {
                    // Shouldn't happen.
                    break;
                }
            }
            return;
        }
        // Definition.
        if (tagName == "dd") {
            flushLine();
            if (!indentStack.isEmpty()) {
                String s = indentStack.peek();
                if (s.equals("dl"))
                    ;
                else if (s.equals("dd")) {
                    // Keep same indentation.
                    return;
                } else
                    Log.error("**** dd: top of stack is " + s);
            } else
                Log.error("**** dd: indentStack unexpectedly empty");
            indentStack.push("dd");
            ++indentLevel;
            return;
        }
        // Term to be defined.
        if (tagName == "dt") {
            flushLine();
            if (!indentStack.isEmpty()) {
                String s = indentStack.peek();
                if (s.equals("dd")) {
                    indentStack.pop(); // <dt> terminating <dd> (javadoc)
                    --indentLevel;
                } else if (s.equals("dl"))
                    ;
                else
                    Log.error("**** dt: top of stack is " + s);
            } else
                Log.error("**** dt: indentStack unexpectedly empty");
            return;
        }
        if (tagName == "img") {
            processImg(tag);
            return;
        }
        if (tagName == "center") {
            flushLine();
            center = true;
            return;
        }
        if (tagName == "/center") {
            flushLine();
            center = false;
            return;
        }
        if (tagName == "hr") {
            flushLine();
            link = null;
            if (currentTable != null) {
                // As wide as the cell, once the table knows how wide that is.
                currentTable.addRule(sourceOffset);
                return;
            }
            for (int i = 0; i < maxChars(); i++)
                textBuffer.append('-');
            flushLine();
            return;
        }
        if (tagName == "ul" || tagName == "ol") {
            // A list in a list's item runs on from the item, as a browser
            // draws it; a list on its own is set off by blank lines.
            if (inList())
                flushLine();
            else
                newLine();
            indentStack.push(tagName);
            ++indentLevel;
            if (tagName == "ol")
                itemNumbers.push(number(getAttribute(tag, "start"), 1));
            return;
        }
        // Never omitted.
        if (tagName == "/ul" || tagName == "/ol") {
            flushLine();
            if (!indentStack.isEmpty()) {
                if (indentStack.pop().equals("ol") && !itemNumbers.isEmpty())
                    itemNumbers.pop();
                --indentLevel;
            }
            if (!inList())
                newLine();
            return;
        }
        // End tag is usually omitted.
        if (tagName == "li") {
            flushLine();
            if ("ol".equals(indentStack.peek())) {
                // value="N" numbers the item N, and those after it on from there.
                final int n = number(getAttribute(tag, "value"), itemNumbers.isEmpty() ? 1 : itemNumbers.pop());
                itemNumbers.push(n + 1);
                // Ending where a bullet would, so the item's text starts where it would.
                final String marker = n + ".";
                textBuffer.append(Utilities.spaces(Math.max(0, getIndent() - marker.length() - 1)));
                textBuffer.append(marker).append(' ');
            } else {
                if (indentStack.size() > 0) {
                    textBuffer.append(Utilities.spaces(getIndent()));
                } else {
                    textBuffer.append(Utilities.spaces(4));
                }
                if (textBuffer.length() >= 2)
                    textBuffer.setCharAt(textBuffer.length() - 2, '\u2022');
            }
            flushSegment(null, 0);
            return;
        }
        if (tagName == "style") {
            skipTag("/style");
            return;
        }
        if (tagName == "table") {
            newLine();
            if (currentTable == null)
                tableOffset = offset;
            tableStack.push(new Enclosing(currentTable, baseIndentLevel, headerCell));
            currentTable = new Table();
            baseIndentLevel = indentLevel;
            headerCell = false;
            return;
        }
        if (tagName == "/table") {
            if (currentTable != null) {
                endTable();
            } else {
                flushLine();
                Log.error("**** /table: table stack imbalance source offset = " + sourceOffset);
            }
            return;
        }
        // </tr> tag may be omittted.
        if (tagName == "tr") {
            flushLine();
            headerCell = false;
            if (currentTable != null)
                currentTable.startRow();
            else
                Log.error("**** tr: currentTable is null source offset = " + sourceOffset);
            return;
        }
        // </td> tag may be omitted.
        if (tagName == "td" || tagName == "th") {
            flushLine();
            if (currentTable != null) {
                headerCell = tagName == "th";
                List<Tuple2<String, String>> attributes = getAttributes(tag);
                currentTable.startCell(
                    colspan(getAttribute(attributes, "colspan")),
                    percent(getAttribute(attributes, "width")));
            } else
                Log.error("**** td: currentTable is null");
            return;
        }
        if (tagName == "/th") {
            flushSegment();
            headerCell = false;
            return;
        }
        if (tagName == "meta") {
            // Ignore change of encoding if we're not loading a file. This can
            // happen when load() is called from MessageBuffer.setText() to
            // process an HTML message.
            if (file == null)
                return;
            String encoding = file.getEncoding();
            // A byte order mark, an encoding asked for, or well-formed
            // UTF-8 has already decided: the tag repeats what detection
            // weighed, or says less than the bytes did. A guess from these
            // bytes has not: a page served without a charset header knows
            // its own charset here, and may overrule it.
            if (encoding != null
                    && (!file.getEncodingGuessed()
                            || byteOrderMarkSkip > 0
                            || EncodingDetector.UTF_8.equalsIgnoreCase(encoding)))
                return;
            List<Tuple2<String, String>> attributes = getAttributes(tag);
            String httpEquiv = getAttribute(attributes, "http-equiv");
            if (httpEquiv != null) {
                if (httpEquiv.toLowerCase(Locale.ROOT).equals("content-type")) {
                    String contentType = getAttribute(attributes, "content");
                    if (contentType != null) {
                        String charset = Utilities.getCharsetFromContentType(contentType);
                        Log.debug("charset = |" + charset + "|");
                        if (charset != null && charset.length() > 0) {
                            String newEncoding = Utilities.getEncodingFromCharset(charset);
                            Log.debug("new encoding = " + newEncoding);
                            if (!newEncoding.equalsIgnoreCase(encoding))
                                throw new EncodingChangeException(newEncoding);
                            Log.debug("no encoding change");
                        }
                    }
                }
            }
            return;
        }
    }

    private void processTitle() {
        StringBuilder sb = new StringBuilder();
        try {
            int c;
            while ((c = reader.read()) >= 0) {
                if (c != '\r')
                    ++sourceOffset;
                if (c == '<') {
                    String tag = gatherTag();
                    if (!isTag(tag, "/title"))
                        Log.error("processTitle unexpected tag " + tag);
                    break;
                } else if (c == '&') {
                    String entity = gatherEntity();
                    sb.append(substituteEntity(entity));
                } else
                    sb.append((char) c);
            }
        }
        catch (IOException e) {
            Log.error(e);
        }
        String title = sb.toString().trim();
        if (lines.getFirstLine() == null) {
            if (textBuffer.length() == 0) {
                if (title.length() < maxChars())
                    textBuffer.append(Utilities.spaces(maxChars() - title.length()));
                textBuffer.append(title);
                flushLine();
            }
        }
    }

    private void processAnchor(String tag) {
        flushSegment();
        List<Tuple2<String, String>> attributes = getAttributes(tag);
        if (attributes != null) {
            for (Tuple2<String, String> pair : attributes) {
                if (pair.first.equals("href"))
                    link = new Link(pair.second.trim());
                else if (pair.first.equals("name")) {
                    if (currentTable != null)
                        // Its offset is known once the table is laid out.
                        cellAnchors.add(new Table.Anchor(pair.second, getCurrentOffset()));
                    else
                        addRef(pair.second, offset);
                }
            }
        }
    }

    private void processEndAnchor() {
        boolean appendSpace = false;
        while (textBuffer.toString().endsWith(" ")) {
            appendSpace = true;
            textBuffer.setLength(textBuffer.length() - 1);
        }
        flushSegment();
        link = null;
        if (appendSpace) {
            textBuffer.append(' ');
            flushSegment();
        }
    }

    private void processImg(String tag) {
        flushSegment();
        List<Tuple2<String, String>> attributes = getAttributes(tag);
        String alt = getAttribute(attributes, "alt");
        String src = getAttribute(attributes, "src");
        String width = getAttribute(attributes, "width");
        String height = getAttribute(attributes, "height");
        int w = 0;
        int h = 0;
        if (width != null) {
            try {
                w = Integer.parseInt(width);
            }
            catch (NumberFormatException ignored) {}
        }
        if (height != null) {
            try {
                h = Integer.parseInt(height);
            }
            catch (NumberFormatException ignored) {}
        }
        // Create image link if appropriate.
        ImageLink imageLink = null;
        if (src != null && src.length() > 0) {
            String lower = src.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".jpg") || lower.endsWith(".gif") || lower.endsWith(".png")) {
                // Only provide image link if image is big enough.
                if (w >= 100 && h >= 100)
                    imageLink = new ImageLink(src);
            }
        }
        if (imageLink != null) {
            imageLink.setSize(w, h);
            imageLink.setAnchor(link);
            if (showImages && currentTable != null && Display.getCharWidth() > 0) {
                // Room for the image in its column, so the columns after it
                // start past it and the image's caption lines up under it.
                final double px = w * UIScale.getScale();
                currentTable.widen((int) Math.ceil(px / Display.getCharWidth()));
            }
            StringBuilder sb = new StringBuilder("[IMAGE");
            if (width != null && height != null) {
                sb.append(' ');
                sb.append(width);
                sb.append('x');
                sb.append(height);
            }
            sb.append(']');
            if (alt != null && (alt = alt.trim()).length() > 0) {
                sb.append(' ');
                sb.append(alt);
            }
            imageLink.setText(sb.toString());
            textBuffer.append(imageLink.getText());
            flushSegment(imageLink, FORMAT_LINK);
        }
        // Add a space if the last character on the line so far is not
        // already a space.
        if (segments == null || segments.size() == 0) {
            // We don't need to add a space at the beginning of the line.
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.size(); i++) {
            HtmlLineSegment segment = (HtmlLineSegment) segments.getSegment(i);
            sb.append(segment.getText());
        }
        if (sb.length() == 0 || sb.charAt(sb.length() - 1) == ' ')
            return;
        // The last character is not a space, so we need to add one.
        textBuffer.append(' ');
        flushSegment(null, FORMAT_WHITESPACE);
    }

    private final void addRef(String ref, int offset) {
        refs.put(ref, offset);
    }

    private static final String getAttribute(String tag, String attributeName) {
        return getAttribute(getAttributes(tag), attributeName);
    }

    private static String getAttribute(List<Tuple2<String, String>> attributes, String attributeName) {
        if (attributes != null) {
            for (int i = attributes.size() - 1; i >= 0; i--) {
                Tuple2<String, String> pair = attributes.get(i);
                if (pair.first.equals(attributeName))
                    return pair.second;
            }
        }
        return null;
    }

    private static List<Tuple2<String, String>> getAttributes(String tag) {
        final int NEUTRAL = 0;
        final int ATTRIBUTE_NAME = 1;
        final int SPACE_BEFORE_EQ = 2;
        final int SPACE_AFTER_EQ = 3;
        final int ATTRIBUTE_VALUE = 4;

        int state = NEUTRAL;
        StringBuilder sb = new StringBuilder();
        String name = null;
        String value = null;
        ArrayList<Tuple2<String, String>> attributes = null;
        char delim = 0;

        final int limit = tag.length();
        int i;
        // Skip past tag name.
        for (i = 0; i < limit; i++) {
            char c = tag.charAt(i);
            if (c == '>')
                return null;
            if (Character.isWhitespace(c)) {
                ++i;
                break;
            }
        }

        for (; i < limit; i++) {
            char c = tag.charAt(i);
            switch (state) {
                case NEUTRAL:
                    if (Character.isWhitespace(c))
                        ;
                    else {
                        sb.setLength(0);
                        sb.append(c);
                        state = ATTRIBUTE_NAME;
                    }
                    break;
                case ATTRIBUTE_NAME:
                    if (c == '=') {
                        name = sb.toString().toLowerCase(Locale.ROOT);
                        sb.setLength(0);
                        state = SPACE_AFTER_EQ;
                    } else if (Character.isWhitespace(c)) {
                        name = sb.toString().toLowerCase(Locale.ROOT);
                        sb.setLength(0);
                        state = SPACE_BEFORE_EQ;
                    } else
                        sb.append(c);
                    break;
                case SPACE_BEFORE_EQ:
                    if (Character.isWhitespace(c))
                        ;
                    else if (c == '=')
                        state = SPACE_AFTER_EQ;
                    else {
                        // An attribute with no value.
                        sb.setLength(0);
                        state = NEUTRAL;
                        if (attributes == null)
                            attributes = new ArrayList<>();
                        attributes.add(new Tuple2<String, String>(name, ""));
                        name = value = null;
                    }
                    break;
                case SPACE_AFTER_EQ:
                    if (Character.isWhitespace(c))
                        ;
                    else if (c == '"' || c == '\'') {
                        delim = c;
                        sb.setLength(0);
                        state = ATTRIBUTE_VALUE;
                    } else {
                        delim = 0;
                        sb.setLength(0);
                        sb.append(c);
                        state = ATTRIBUTE_VALUE;
                    }
                    break;
                case ATTRIBUTE_VALUE:
                    if (delim != 0) {
                        if (c == delim) {
                            value = sb.toString();
                            sb.setLength(0);
                            state = NEUTRAL;
                            if (attributes == null)
                                attributes = new ArrayList<>();
                            attributes.add(new Tuple2<String, String>(name, value));
                            name = value = null;
                        } else if (c == '&') {
                            StringBuilder sbEntity = new StringBuilder();
                            sbEntity.append('&');
                            for (++i; i < limit; i++) {
                                c = tag.charAt(i);
                                if (c == delim) {
                                    // Not really an entity.
                                    sb.append(sbEntity.toString());
                                    // Let outer loop handle the delimiter.
                                    --i;
                                    break;
                                }
                                sbEntity.append(c);
                                if (c == ';') {
                                    sb.append(substituteEntity(sbEntity.toString()));
                                    break;
                                }
                            }
                        } else
                            sb.append(c);
                    } else {
                        // Attribute value is not enclosed in quotes.
                        if (c == '>' || Character.isWhitespace(c)) {
                            value = sb.toString();
                            sb.setLength(0);
                            state = NEUTRAL;
                            if (attributes == null)
                                attributes = new ArrayList<>();
                            attributes.add(new Tuple2<String, String>(name, value));
                            name = value = null;
                        } else if (c == '&') {
                            StringBuilder sbEntity = new StringBuilder();
                            sbEntity.append('&');
                            for (++i; i < limit; i++) {
                                c = tag.charAt(i);
                                if (c == ' ' || c == '>') {
                                    // Reached end of attribute. Back up one char.
                                    --i;
                                    // We've already got the whole entity (if it is one).
                                    break;
                                }
                                sbEntity.append(c);
                                if (c == ';')
                                    break;
                            }
                            sb.append(substituteEntity(sbEntity.toString()));
                        } else
                            sb.append(c);
                    }
                    break;
            }
        }

        return attributes;
    }

    // tagName can be e.g. "table" or "/table".
    private static boolean isTag(String s, String tagName) {
        Debug.assertTrue(tagName.indexOf('<') < 0);
        Debug.assertTrue(tagName.indexOf('>') < 0);
        Debug.assertTrue(tagName.indexOf(' ') < 0);

        // Shortest possible tag is "<a>".
        if (s == null || s.length() < 3)
            return false;
        if (s.charAt(0) != '<')
            return false;
        int length = tagName.length();
        if (s.length() < length + 2)
            return false;
        if (!s.regionMatches(true, 1, tagName, 0, length))
            return false;
        // Char after tag name must be whitespace or '>'.
        char c = s.charAt(length + 1);
        return c == '>' || Character.isWhitespace(c);
    }

    private String gatherTag() {
        final int TAG_NAME = 0;
        final int NEUTRAL = 1;
        final int ATTRIBUTE_NAME = 2;
        final int SPACE_BEFORE_EQ = 3;
        final int SPACE_AFTER_EQ = 4;
        final int ATTRIBUTE_VALUE = 5;
        final int MARKED_SECTION = 6;
        final int BANG = 7;
        final int INVALID = 8;

        StringBuilder sb = new StringBuilder(256);
        sb.append('<');
        int length = 1;
        int state = TAG_NAME;
        char delim = 0;

        int ch;

        try {
            while ((ch = reader.read()) >= 0) {
                char c = (char) ch;
                if (c == '<') {
                    // We only expect to see a '<' inside a quoted attribute value.
                    // An actual example from msnbc.com: <a href="<!--none-->">
                    if (state != ATTRIBUTE_VALUE || delim == 0) {
                        Log.error("unexpected '<' sourceOffset = " + sourceOffset);
                        reader.unread(c);
                        return sb.toString();
                    }
                }
                if (c != '\r')
                    ++sourceOffset;
                // Ignore whitespace after initial "<" or "</".
                if (c <= ' ') {
                    if (length == 1)
                        continue;
                    if (length == 2 && sb.charAt(1) == '/')
                        continue;
                }
                sb.append(c);
                ++length;
                switch (state) {
                    case TAG_NAME:
                        if (c == '>') {
                            // End of tag, no attributes.
                            return sb.toString();
                        } else if (Character.isWhitespace(c)) {
                            // Reached end of tag name.
                            state = NEUTRAL;
                        } else if (length == 2 && c == '!') {
                            state = BANG;
                        } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_' || c == ':') {
                            ; // OK at any time
                        } else if (length == 2 && (c == '/' || c == '!')) {
                            ; // OK as second char only
                        } else if (length > 2 && ((c >= '0' && c <= '9') || c == '-' || c == '.')) {
                            ; // OK second char or later
                        } else {
                            // Not really a tag.
                            Log.error("invalid tag sourceOffset = " + sourceOffset);
                            state = INVALID;
                        }
                        break;
                    case BANG:
                        if (c == '>') {
                            return sb.toString();
                        } else if (length == 4 && sb.toString().equals("<!--")) {
                            // Start of comment.
                            return sb.toString();
                        } else if (length == 3 && sb.toString().equals("<![")) {
                            state = MARKED_SECTION;
                        }
                        break;
                    case NEUTRAL:
                        if (c == '>')
                            return sb.toString();
                        else if (!Character.isWhitespace(c))
                            state = ATTRIBUTE_NAME;
                        break;
                    case ATTRIBUTE_NAME:
                        if (c == '>')
                            return sb.toString();
                        else if (c == '=')
                            state = SPACE_AFTER_EQ;
                        else if (Character.isWhitespace(c))
                            state = SPACE_BEFORE_EQ;
                        break;
                    case SPACE_BEFORE_EQ:
                        if (c == '>')
                            return sb.toString();
                        else if (Character.isWhitespace(c))
                            ;
                        else if (c == '=')
                            state = SPACE_AFTER_EQ;
                        else {
                            // An attribute with no value.
                            state = NEUTRAL;
                        }
                        break;
                    case SPACE_AFTER_EQ:
                        if (c == '>')
                            return sb.toString();
                        else if (Character.isWhitespace(c))
                            ;
                        else if (c == '"' || c == '\'') {
                            delim = c;
                            state = ATTRIBUTE_VALUE;
                        } else {
                            delim = 0;
                            state = ATTRIBUTE_VALUE;
                        }
                        break;
                    case ATTRIBUTE_VALUE:
                        if (delim != 0) {
                            if (c == delim)
                                state = NEUTRAL;
                        } else {
                            // Attribute value is not enclosed in quotes.
                            if (c == '>')
                                return sb.toString();
                            else if (Character.isWhitespace(c))
                                state = NEUTRAL;
                        }
                        break;
                    case MARKED_SECTION:
                        if (c == '>') {
                            if (sb.toString().endsWith("]>"))
                                return sb.toString();
                        }
                        break;
                    case INVALID:
                        if (c == '>') {
                            Log.error("invalid tag |" + sb.toString() + "| sourceOffset = " + sourceOffset);
                            return sb.toString();
                        }
                        break;
                }
            }
        }
        catch (IOException e) {
            Log.error(e);
        }

        return sb.toString();
    }

    private void processEntity() {
        String entity = gatherEntity();
        doText(substituteEntity(entity));
    }

    private String gatherEntity() {
        StringBuilder sb = new StringBuilder();
        sb.append('&');
        try {
            int c;
            while ((c = reader.read()) >= 0) {
                if (c == '<' || c == '&') {
                    reader.unread(c);
                    break;
                }
                if (c != '\r')
                    ++sourceOffset;
                sb.append((char) c);
                if (c == ';')
                    break;
                if (c == ' ')
                    break;
            }
        }
        catch (IOException e) {
            Log.error(e);
        }
        return sb.toString();
    }

    private static String substituteEntity(String entity) {
        final int length = entity.length();
        if (length < 2)
            return entity;
        if (entity.equals("& "))
            return entity; // Not really an entity.
        if (entity.charAt(1) == '#') {
            // Remove leading "&#" and trailing ';' if present.
            String s;
            if (entity.charAt(length - 1) == ';')
                s = entity.substring(2, length - 1);
            else
                s = entity.substring(2);

            int n = -1;
            try {
                n = Integer.parseInt(s);
            }
            catch (NumberFormatException ignored) {}

            if (n >= 0) {
                switch (n) {
                    case 145: // Left single quote.
                    case 146: // Right single quote.
                        return "'";
                    case 147: // Left double quote.
                    case 148: // Right double quote.
                        return "\"";
                    case 149: // Bullet.
                        return String.valueOf((char) 8226);
                    case 150: // En dash.
                        return "-";
                    case 151: // Em dash.
                        return "--";
                    case 153:
                        return "(TM)";
                    case 174:
                        return "(R)";
                    default:
                        return String.valueOf((char) n);
                }
            }
        }

        // Remove leading '&' and trailing ';' if present.
        String s;
        if (entity.charAt(length - 1) == ';')
            s = entity.substring(1, length - 1).intern();
        else
            s = entity.substring(1).intern();

        if (s == "quot")
            return "\"";
        else if (s == "trade") // 153
            return "(TM)";
        else if (s == "nbsp")
            return String.valueOf((char) 160);
        else if (s == "copy")
            return String.valueOf((char) 169);
        else if (s == "laquo")
            return String.valueOf((char) 171);
        else if (s == "reg") // 174
            return "(R)";
        else if (s == "acute")
            return String.valueOf((char) 180);
        else if (s == "auml")
            return String.valueOf((char) 228);
        else if (s == "middot")
            return String.valueOf((char) 183);
        else if (s == "raquo")
            return String.valueOf((char) 187);
        else if (s == "eacute")
            return String.valueOf((char) 233);
        else if (s == "iuml")
            return String.valueOf((char) 239);
        else if (s == "mdash")
            return String.valueOf((char) 8212);
        else if (s == "larr")
            return String.valueOf((char) 8592);
        else if (s == "uarr")
            return String.valueOf((char) 8593);
        else if (s == "rarr")
            return String.valueOf((char) 8594);
        else if (s == "darr")
            return String.valueOf((char) 8595);
        else if (s == "ldquo")
            return String.valueOf((char) 8220);
        else if (s == "rdquo")
            return String.valueOf((char) 8221);
        else if (s == "bull")
            return String.valueOf((char) 8226);
        else if (s == "AElig")
            return "AE";
        else if (s == "amp")
            return "&";
        else if (s == "lt")
            return "<";
        else if (s == "gt")
            return ">";
        else
            return entity;
    }

    private void skipComment() {
        StringBuilder sb = new StringBuilder();
        try {
            int c;
            while ((c = reader.read()) >= 0) {
                if (c != '\r')
                    ++sourceOffset;
                sb.append((char) c);
                if (c == '>' && sb.toString().endsWith("-->"))
                    return;
            }
        }
        catch (IOException e) {
            Log.error(e);
        }
    }

    private void skipTag(String tagName) {
        try {
            int c;
            while ((c = reader.read()) >= 0) {
                if (c != '\r')
                    ++sourceOffset;
                if (c == '<') {
                    String tag = gatherTag();
                    if (isTag(tag, tagName))
                        return;
                }
            }
        }
        catch (IOException e) {
            Log.error(e);
        }
    }

    private void skipScript() {
        try {
            int c;
            while ((c = reader.read()) >= 0) {
                if (c != '\r')
                    ++sourceOffset;
                if (c == '<') {
                    if (readEndScriptTag())
                        return;
                }
            }
        }
        catch (IOException e) {
            Log.error(e);
        }
    }

    private boolean readEndScriptTag() {
        final String s = "</script>";
        final int length = s.length();
        StringBuilder sb = new StringBuilder();
        sb.append('<');
        try {
            int c;
            while ((c = reader.read()) >= 0) {
                if (c != '\r')
                    ++sourceOffset;
                sb.append(Character.toLowerCase((char) c));
                if (sb.length() < length) {
                    if (!s.startsWith(sb.toString()))
                        return false;
                } else
                    return s.equals(sb.toString());
            }
        }
        catch (IOException e) {
            Log.error(e);
        }
        return false;
    }

    private void doText(String s) {
        final int length = s.length();
        for (int i = 0; i < length; i++)
            doChar(s.charAt(i));
    }

    private void doChar(char c) {
        if (preformatted) {
            switch (c) {
                case '\t':
                    final int spaces = 8 - getCurrentOffset() % 8;
                    for (int i = spaces - 1; i >= 0; i--)
                        textBuffer.append(' ');
                    break;
                case '\r':
                    break;
                case '\n':
                    flushSegment();
                    appendLine(segments);
                    segments = null;
                    break;
                default:
                    textBuffer.append(c);
                    break;
            }
            return;
        }

        switch (c) {
            case 133: // Ellipsis.
                textBuffer.append("...");
                break;
            case 145: // Left single quote.
            case 146: // Right single quote.
                textBuffer.append('\'');
                break;
            case 147: // Left double quote.
            case 148: // Right double quote.
                textBuffer.append('"');
                break;
            case 149: // Bullet.
                textBuffer.append((char) 8226);
                break;
            case 150:
                // En dash.
                textBuffer.append('-');
                break;
            case 151:
                // Em dash.
                textBuffer.append("--");
                break;
            case 153:
                textBuffer.append("(TM)");
                break;
            case '\n':
            case '\t':
            case ' ':
                // Append a space unless the preceding character was a space
                // or non-breaking space.
                if (textBuffer.length() > 0) {
                    char preceding = textBuffer.charAt(textBuffer.length() - 1);
                    if (preceding != ' ' && preceding != 160)
                        textBuffer.append(' ');
                } else if (segments != null && segments.size() > 0) {
                    // Check the last character in the previous segment.
                    HtmlLineSegment seg = (HtmlLineSegment) segments.getLastSegment();
                    String s = seg.getText();
                    if (s.length() == 0)
                        textBuffer.append(' ');
                    else {
                        char preceding = s.charAt(s.length() - 1);
                        if (preceding != ' ' && preceding != 160)
                            textBuffer.append(' ');
                    }
                }
                break;
            case '\r':
                break;
            default:
                // A non-whitespace character.
                // Indent if we're at the beginning of the line.
                maybeIndent();
                textBuffer.append(c);
                break;
        }

        if (Character.isWhitespace(c))
            maybeWrap();
    }

    private void maybeIndent() {
        if (getIndent() > 0) {
            if (segments == null && textBuffer.length() == 0) {
                textBuffer.append(Utilities.spaces(getIndent()));
                flushSegment(null, FORMAT_WHITESPACE);
            }
        }
    }

    // The indent of the list or quote the text is in; in a table cell, of
    // those inside the cell.
    private final int getIndent() {
        return Math.max(0, indentLevel - baseIndentLevel) * 4;
    }

    // Whether the text is in a list's item.
    private boolean inList() {
        final String list = indentStack.peek();
        return "ul".equals(list) || "ol".equals(list);
    }

    private int getCurrentOffset() {
        int currentOffset = 0;
        if (segments != null) {
            for (int i = segments.size() - 1; i >= 0; i--)
                currentOffset += segments.getSegment(i).length();
        }
        currentOffset += textBuffer.length();
        return currentOffset;
    }

    private final void flushSegment() {
        flushSegment(true);
    }

    private void flushSegment(boolean wrap) {
        if (textBuffer.length() > 0) {
            if (wrap)
                maybeWrap();
            int format = 0;
            if (link != null)
                format |= FORMAT_LINK;
            if (bold || strong || heading || headerCell)
                format |= FORMAT_BOLD;
            if (italic || emphasis)
                format |= FORMAT_ITALIC;
            if (whitespace)
                format |= FORMAT_WHITESPACE;
            if (code > 0)
                format |= FORMAT_CODE;
            if (segments == null)
                segments = new LineSegmentList();
            segments.addSegment(new HtmlLineSegment(textBuffer.toString(), format, link));
            offset += textBuffer.length();
            textBuffer.setLength(0);
        }
    }

    private void flushSegment(Link link, int format) {
        if (textBuffer.length() > 0) {
            if (segments == null)
                segments = new LineSegmentList();
            segments.addSegment(new HtmlLineSegment(textBuffer.toString(), format, link));
            offset += textBuffer.length();
            textBuffer.setLength(0);
        }
    }

    private void maybeWrap() {
        // A table cell is wrapped to its column when the table is laid out.
        if (preformatted || currentTable != null)
            return;
        int currentOffset = getCurrentOffset();
        int limit = maxChars();
        if (currentOffset > limit) {
            int length = textBuffer.length();

            // Cumulative length of preceding segments.
            int preceding = currentOffset - length;

            final String text = textBuffer.toString();
            int index = text.lastIndexOf(' ');
            while (index >= 0 && preceding + index > limit)
                index = text.lastIndexOf(' ', index - 1);

            if (index >= 0) {
                // Found a suitable break.
                String remainder = text.substring(index + 1);
                textBuffer.setLength(index); // Trims trailing space.
                flushSegment(false); // No wrap!
                if (segments != null) {
                    lines.appendLine(new WebLine(segments, sourceOffset));
                    ++offset; // Line separator always counts as 1.
                    segments = null;
                }
                maybeIndent();
                textBuffer.append(remainder);
            } else {
                // No suitable break in text buffer: break before the word
                // the line ends with, which may be several segments, as
                // "(" and the code after it.
                textBuffer.setLength(0);
                if (segments != null && segments.size() > 0) {
                    final int last = segments.size() - 1;
                    // The segment with the word's start after its last space; not the indent's.
                    int split = last;
                    while (split >= 0
                            && (segments.getSegment(split).getFormat() & FORMAT_WHITESPACE) == 0
                            && segments.getSegment(split).getText().lastIndexOf(' ') < 0)
                        --split;
                    final List<LineSegment> moved = new ArrayList<>();
                    if (split >= 0 && (segments.getSegment(split).getFormat() & FORMAT_WHITESPACE) == 0) {
                        final HtmlLineSegment at = (HtmlLineSegment) segments.getSegment(split);
                        final String segmentText = at.getText();
                        final int space = segmentText.lastIndexOf(' ');
                        final String tail = segmentText.substring(space + 1);
                        if (tail.length() > 0)
                            moved.add(new HtmlLineSegment(tail, at.getFormat(), at.getLink()));
                        for (int i = split + 1; i <= last; i++)
                            moved.add(segments.getSegment(i));
                        for (int i = last; i > split; i--)
                            segments.removeSegment(segments.getSegment(i));
                        segments.setSegment(
                            split,
                            new HtmlLineSegment(segmentText.substring(0, space), at.getFormat(), at.getLink()));
                        // We're removing a trailing space. Adjust offset accordingly.
                        --offset;
                    } else {
                        // No break. Move last segment to current line.
                        moved.add(segments.getSegment(last));
                        segments.removeSegment(segments.getSegment(last));
                    }
                    lines.appendLine(new WebLine(segments, sourceOffset));
                    // Line separator always counts as 1.
                    ++offset;
                    segments = null;
                    if (!moved.isEmpty()) {
                        maybeIndent();
                        if (segments == null)
                            segments = new LineSegmentList();
                        for (LineSegment m : moved)
                            segments.addSegment(m);
                    }
                }

                maybeIndent();
                textBuffer.append(text);
                flushSegment(false); // No wrap!
            }
        }
    }

    // Returns true if it does anything.
    private boolean flushLine() {
        flushSegment();
        if (centered() && currentTable == null && segments != null) {
            int length = getCurrentOffset();
            if (maxChars() > length) {
                int numSpaces = (maxChars() - length) / 2;
                if (numSpaces > 0) {
                    segments.addSegment(0, new HtmlLineSegment(Utilities.spaces(numSpaces), FORMAT_WHITESPACE, null));
                    offset += numSpaces;
                }
            }
        }
        // In a table, refs with no text after them end a line too, so that
        // they stay in their cell.
        if (segments != null || (currentTable != null && !cellAnchors.isEmpty())) {
            appendLine(segments);
            segments = null;
            return true;
        } else
            return false;
    }

    private void newLine() {
        flushLine();
        if (currentTable != null) {
            if (currentTable.needsBlankLine())
                currentTable.addBlankLine(sourceOffset);
            return;
        }
        Line lastLine = lines.getLastLine();
        if (lastLine != null && lastLine.length() > 0 && !lastLine.isBlank()) {
            lines.appendLine(new WebLine(sourceOffset));
            ++offset;
        }
    }

    // Ends a line: onto the page, or into the table cell being gathered.
    private void appendLine(LineSegmentList list) {
        if (currentTable != null) {
            currentTable.addLine(list, List.copyOf(cellAnchors), sourceOffset, preformatted);
            cellAnchors.clear();
        } else {
            lines.appendLine(list != null ? new WebLine(list, sourceOffset) : new WebLine(sourceOffset));
            ++offset; // Line separator always counts as 1.
        }
    }

    // Ends the table being gathered: into the cell of the table around it,
    // or laid out onto the page.
    private void endTable() {
        flushLine();
        final Table table = currentTable;
        final Enclosing enclosing = tableStack.pop();
        final int indent = Math.max(0, baseIndentLevel - enclosing.baseIndentLevel()) * 4;
        currentTable = enclosing.table();
        baseIndentLevel = enclosing.baseIndentLevel();
        headerCell = enclosing.headerCell();
        if (currentTable != null)
            currentTable.addTable(table, indent);
        else
            emit(table, indent);
    }

    // Lays out a table onto the page, indent columns in.
    private void emit(Table table, int indent) {
        // Gathering the table's text moved offset on; it is counted again
        // as laid out.
        offset = tableOffset;
        for (Table.Rendered rendered : table.render(maxChars() - indent)) {
            final LineSegmentList list = rendered.segments();
            final int shift = list.size() > 0 ? indent : 0;
            if (shift > 0)
                list.addSegment(0, new HtmlLineSegment(Utilities.spaces(shift), FORMAT_WHITESPACE, null));
            for (Table.Anchor anchor : rendered.anchors())
                addRef(anchor.name(), offset + shift + anchor.col());
            final WebLine line =
                    list.size() > 0 ? new WebLine(list, rendered.sourceOffset()) : new WebLine(rendered.sourceOffset());
            lines.appendLine(line);
            offset += line.length() + 1; // Line separator always counts as 1.
        }
    }

    // How many columns a cell spans.
    private static int colspan(String s) {
        return Math.clamp(number(s, 1), 1, 100);
    }

    // An attribute's whole number, or otherwise when it has none.
    private static int number(String s, int otherwise) {
        if (s != null) {
            try {
                return Integer.parseInt(s.trim());
            }
            catch (NumberFormatException ignored) {}
        }
        return otherwise;
    }

    // A width="N%" as N. A width in pixels says nothing about text, and is 0.
    private static int percent(String s) {
        if (s != null && (s = s.trim()).endsWith("%")) {
            try {
                return Math.clamp(Integer.parseInt(s.substring(0, s.length() - 1).trim()), 0, 100);
            }
            catch (NumberFormatException e) {
                Log.error(e);
            }
        }
        return 0;
    }

    private final int maxChars() {
        //         if (maxChars == 0) {
        //             // We have to be careful here because this might get called before
        //             // the display is initialized if we're opening a file on the
        //             // command line.
        //             Display display = Editor.currentEditor().getDisplay();
        //             int displayWidth = display.getWidth();
        //             if (displayWidth > 0) {
        //                 int charWidth = display.getCharWidth();
        //                 if (charWidth > 0)
        //                     maxChars = display.getWidth() / charWidth - 2;
        //             }
        //             if (maxChars <= 0)
        //                 maxChars = 80;
        //         }
        Debug.assertTrue(maxChars == 80);
        return maxChars;
    }

    private static class EncodingChangeException extends Exception {
        private String newEncoding;

        EncodingChangeException(String newEncoding) {
            this.newEncoding = newEncoding;
        }

        String getNewEncoding() {
            return newEncoding;
        }
    }
}
