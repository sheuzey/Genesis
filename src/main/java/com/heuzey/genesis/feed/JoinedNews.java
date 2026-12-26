package com.heuzey.genesis.feed;

import com.heuzey.genesis.feed.FeedEvent.State;
import com.heuzey.genesis.feed.FeedEvent.Status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** Several sources of news as one. If one stops, the others go on, and the state says which one it is. */
public final class JoinedNews implements NewsFeed {

    /** @param name for messages */
    public record Source(String name, NewsFeed feed) {
    }

    /** What one source says to one listener. */
    private final class Part implements Listener {
        private final Source source;
        private final Joint joint;
        private State state;

        Part(Source source, Joint joint) {
            this.source = source;
            this.joint = joint;
        }

        @Override
        public void onHeadline(Headline headline) {
            joint.listener.onHeadline(headline);
        }

        @Override
        public void onState(State newState) {
            synchronized (joint) {
                state = newState;
                joint.listener.onState(joint.state());
            }
        }

        @Override
        public void onReach(Set<Headline.Kind> kinds, Instant since) {
            joint.listener.onReach(kinds, since);
        }

        private State named() {
            return state.detail().isEmpty() || state.detail().contains(source.name) ? state
                    : new State(state.status(), source.name + ": " + state.detail(), state.at());
        }
    }

    private final class Joint {
        private final Listener listener;
        private final List<Part> parts;

        Joint(Listener listener) {
            this.listener = listener;
            parts = sources.stream().map(s -> new Part(s, this)).toList();
        }

        /** Trouble comes first. Live only means that all are, and then the state has the hints of those that are not set up. */
        private State state() {
            List<State> known = new ArrayList<>();
            for (Part p : parts) {
                if (p.state != null) {
                    known.add(p.named());
                }
            }
            for (Status s : List.of(Status.FAILED, Status.RECONNECTING, Status.CONNECTING)) {
                for (State k : known) {
                    if (k.status() == s) {
                        return k;
                    }
                }
            }
            Instant at = known.getLast().at();
            return known.size() < parts.size() ? new State(Status.CONNECTING, "", at)
                    : new State(Status.LIVE, known.stream().map(State::detail).filter(d -> !d.isEmpty()).collect(Collectors.joining(". ")), at);
        }
    }

    private final List<Source> sources;
    private final Map<Listener, Joint> joints = new ConcurrentHashMap<>();

    public JoinedNews(Source... sources) {
        this.sources = List.of(sources);
    }

    @Override
    public void subscribe(String symbol, Listener listener) {
        Joint joint = new Joint(listener);
        joints.put(listener, joint);
        joint.parts.forEach(p -> p.source.feed.subscribe(symbol, p));
    }

    @Override
    public void unsubscribe(Listener listener) {
        Joint joint = joints.remove(listener);
        if (joint != null) {
            joint.parts.forEach(p -> p.source.feed.unsubscribe(p));
        }
    }

    @Override
    public void more(String symbol, Set<Headline.Kind> kinds) {
        sources.forEach(s -> s.feed.more(symbol, kinds));
    }
}
