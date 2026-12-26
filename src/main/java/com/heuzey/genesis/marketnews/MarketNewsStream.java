package com.heuzey.genesis.marketnews;

import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.net.ServiceException;
import com.heuzey.genesis.net.SocketStream;
import com.heuzey.genesis.net.TextSocket;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** MarketNewsAPI's stream. It sends an article as soon as it has it, and the same one again with its text a little later. */
public final class MarketNewsStream extends SocketStream {

    /** The other one, with /summaries at the end, waits some seconds for a summary. */
    public static final URI ADDRESS = URI.create("wss://ws.marketnewsapi.com/v1/stream");
    /** All press releases. */
    public static final String RELEASES = "type:press_release";

    public interface Listener {
        void onArticle(JsonNode article, Arrival at);

        /** The plan allows no more articles today. The connection stays, and they go on at midnight UTC. */
        void onDailyLimit();

        void onLost(String reason);
    }

    private final Listener listener;
    private final CompletableFuture<Void> welcome = new CompletableFuture<>();
    private volatile CompletableFuture<Void> answer = new CompletableFuture<>();

    private MarketNewsStream(Listener listener) {
        this.listener = listener;
    }

    public static MarketNewsStream connect(HttpClient http, URI address, MarketNewsRest rest, Listener listener) throws Exception {
        String key = rest.key();
        MarketNewsStream stream = new MarketNewsStream(listener);
        stream.open("marketnews-stream", http, address, Map.of(), stream.new Receiver());
        try {
            // In a message and not in the address, which could end up in a log.
            stream.send(Json.MAPPER.createObjectNode().put("action", "auth").put("api_key", key).toString());
            await(stream.welcome, "login");
        } catch (Exception e) {
            stream.close();
            throw e;
        }
        return stream;
    }

    static String channel(String symbol) {
        return "ticker:" + MarketNews.plain(symbol);
    }

    public void subscribe(String channel) throws Exception {
        change("subscribe", channel);
    }

    public void unsubscribe(String channel) throws Exception {
        change("unsubscribe", channel);
    }

    private synchronized void change(String action, String channel) throws Exception {
        CompletableFuture<Void> next = new CompletableFuture<>();
        answer = next;
        ObjectNode request = Json.MAPPER.createObjectNode().put("action", action);
        request.putArray("channels").add(channel);
        send(request.toString());
        await(next, action);
    }

    private static void await(CompletableFuture<Void> step, String name) throws Exception {
        try {
            step.get(15, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof ServiceException s ? s : new IOException("MarketNewsAPI " + name + " failed: " + e.getCause().getMessage());
        } catch (TimeoutException e) {
            throw new IOException("MarketNewsAPI " + name + " got no answer");
        }
    }

    private final class Receiver implements TextSocket.Handler {

        @Override
        public void onText(String text, Arrival at) {
            JsonNode message = Json.MAPPER.readTree(text);
            switch (message.path("type").asString("")) {
                case "article" -> listener.onArticle(message.path("data"), at);
                case "welcome" -> welcome.complete(null);
                case "subscribed", "unsubscribed" -> answer.complete(null);
                case "error" -> {
                    String code = message.path("code").asString("");
                    if (code.equals("ws_daily_limit")) {
                        listener.onDailyLimit();
                    } else {
                        fail(new ServiceException("MarketNewsAPI refused a request: " + code, true));
                    }
                }
                default -> {
                    // Heartbeats, and whatever they add.
                }
            }
        }

        @Override
        public void onLost(String reason, int code) {
            fail(switch (code) {
                case 4001 -> new ServiceException("MarketNewsAPI does not know this key", true);
                case 4003 -> new ServiceException("This MarketNewsAPI plan has no live news. The trial and Pro have it", true);
                case 4008 -> new ServiceException("MarketNewsAPI has another connection open with this key", false);
                default -> new IOException(reason);
            });
            listener.onLost(reason);
        }

        private void fail(IOException e) {
            welcome.completeExceptionally(e);
            answer.completeExceptionally(e);
        }
    }
}
