/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.armedbear.j.CompletionRequest;
import org.armedbear.j.mode.clojure.ClojureIndex;
import org.armedbear.j.mode.clojure.ClojureSourceNamespace;

/** Capture in-memory routes on the EDT; resolve the source's canonical project only on a worker. */
public final class ClojureCompletionContext {
    public static final String PROJECT = "project";
    private static final String CONNECTION = "connection", TOOLING = "tooling", USER_NS = "user-ns", SOURCE = "source";

    record Target(String project, NreplSession session, String namespace, String toolingId, boolean inheritsUserNs) {
        boolean isCurrent() {
            ClojureRuntime runtime = ClojureExtension.runtime();
            if (runtime == null || !runtime.isCurrent(project, session))
                return false;
            var route = session.completionRoute();
            return route != null && toolingId.equals(route.toolingId())
                    && (!inheritsUserNs || namespace.equals(route.userNamespace()));
        }
    }

    private ClojureCompletionContext() {
    }

    static Target resolve(CompletionRequest request, ClojureIndex index) {
        return resolve(request.context(), index, request.caretOffset());
    }

    static Target resolve(Map<String, String> context, ClojureIndex index, int offset) {
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime == null)
            return null;
        String source = context.get(SOURCE);
        String project = source == null ? context.get(PROJECT) : projectForSource(source);
        String connection = context.get(CONNECTION + project);
        if (project == null || connection == null)
            return null;
        String tooling = context.get(TOOLING + project);
        String namespace = context.get(USER_NS + project);
        boolean inherits = true;
        if (source != null) {
            var declared = ClojureSourceNamespace.find(index, offset).orElse(null);
            if (declared != null) {
                if (!declared.complete() || declared.name() == null || declared.name().isEmpty())
                    return null;
                namespace = declared.name();
                inherits = false;
            }
        }
        NreplSession session = runtime.session(project).orElse(null);
        if (namespace == null || session == null || !connection.equals(session.connectionId()))
            return null;
        Target target = new Target(project, session, namespace, tooling, inherits);
        return target.isCurrent() ? target : null;
    }

    /** Local Files already hold their canonical paths. Only an ancestor can own this source;
     * the worker verifies the captured project against the actual marker/association. */
    public static Map<String, String> sourceContext(String path) {
        Map<String, String> context = null;
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime != null && path != null) {
            var parent = java.nio.file.Path.of(path).getParent();
            for (; parent != null; parent = parent.getParent()) {
                String project = parent.toString();
                var session = runtime.session(project).orElse(null);
                if (session != null) {
                    if (context == null) {
                        context = new HashMap<>();
                        context.put(SOURCE, path);
                    }
                    capture(context, project, session);
                }
            }
        }
        return context != null ? context : Map.of();
    }

    private static void capture(Map<String, String> context, String project, NreplSession session) {
        var route = session.completionRoute();
        if (route == null)
            return;
        if (route.userNamespace() != null)
            context.put(USER_NS + project, route.userNamespace());
        context.put(CONNECTION + project, session.connectionId());
        context.put(TOOLING + project, route.toolingId());
    }

    public static Map<String, String> replContext(ClojureReplBuffer repl) {
        Map<String, String> context = new HashMap<>();
        context.put(PROJECT, repl.projectKey());
        // A queued prompt update may still describe a previous namespace or generation.
        ClojureRuntime runtime = ClojureExtension.runtime();
        if (runtime != null)
            runtime.session(repl.projectKey()).ifPresent(session -> capture(context, repl.projectKey(), session));
        return context;
    }

    /**
     * The project key for a source file, resolved off the EDT with the same
     * rules as connect: nearest marker, else the nearest associated directory
     * strictly nearer, else the file's own directory. Null when the path is
     * unusable.
     */
    private static String projectForSource(String path) {
        try {
            Optional<ClojureConnect.ProjectKey> key = ClojureConnect.projectKey(path,
                    start -> ClojureAssociations.standard().flatMap(store -> store.associatedDirectory(start)));
            return key.map(found -> ProjectDiscovery.key(found.directory())).orElse(null);
        }
        catch (RuntimeException failure) {
            return null;
        }
    }
}
