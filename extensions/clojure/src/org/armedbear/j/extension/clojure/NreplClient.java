/* Copyright (C) 2026 Kevin Krouse
 * Licensed under the GNU General Public License, version 2 or later. */
package org.armedbear.j.extension.clojure;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Extension-owned, project-keyed nREPL sessions; never a global language client. */
public final class NreplClient implements AutoCloseable {
    public static final class Handle {
        private final String projectKey;
        private final NreplConnection.Endpoint endpoint;
        private final NreplJournal journal;
        private final NreplSession session;

        Handle(String projectKey, NreplConnection.Endpoint endpoint, NreplJournal journal, NreplSession session) {
            this.projectKey = projectKey;
            this.endpoint = endpoint;
            this.journal = journal;
            this.session = session;
        }

        public String projectKey() { return projectKey; }
        public NreplConnection.Endpoint endpoint() { return endpoint; }
        public NreplJournal journal() { return journal; }
        public NreplSession session() { return session; }
    }

    private final Map<String, Handle> connections = new ConcurrentHashMap<>();
    private volatile boolean closed;

    /**
     * Starts a connection for {@code projectKey}, replacing any existing one.
     * Returns immediately; readiness settles through {@code handle.session().ready()}.
     */
    public Handle connect(String projectKey, NreplConnection.Endpoint endpoint, Consumer<NreplSession.Event> events) {
        return connect(projectKey, endpoint, new NreplJournal(), events);
    }

    /**
     * Starts a connection with a caller-owned journal, so a messages console can
     * read the protocol trace and diagnostics this connection writes.
     */
    public synchronized Handle connect(String projectKey, NreplConnection.Endpoint endpoint, NreplJournal journal,
            Consumer<NreplSession.Event> events) {
        Objects.requireNonNull(projectKey);
        Objects.requireNonNull(endpoint);
        Objects.requireNonNull(journal);
        if (closed)
            throw new IllegalStateException("nREPL client is closed");
        NreplSession session = NreplSession.connect(endpoint, journal, events);
        Handle handle = new Handle(projectKey, endpoint, journal, session);
        Handle previous = connections.put(projectKey, handle);
        if (previous != null)
            previous.session.close();
        return handle;
    }

    public Optional<Handle> session(String projectKey) {
        return Optional.ofNullable(connections.get(projectKey));
    }

    public boolean isConnected(String projectKey) {
        Handle handle = connections.get(projectKey);
        return handle != null && handle.session.state() != NreplSession.State.CLOSED;
    }

    public synchronized void disconnect(String projectKey) {
        Handle handle = connections.remove(projectKey);
        if (handle != null)
            handle.session.close();
    }

    @Override
    public synchronized void close() {
        closed = true;
        List<Handle> all = new ArrayList<>(connections.values());
        connections.clear();
        for (Handle handle : all)
            handle.session.close();
    }
}
