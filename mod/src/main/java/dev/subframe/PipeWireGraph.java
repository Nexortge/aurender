package dev.subframe;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;

import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What is in PipeWire's graph (nodes, ports, links, clients, the default devices), kept up to date from
 * {@code pw-dump --monitor}, and which links Aurender's recorder node needs: every output port of a program's playback
 * stream (and of the default mic) to the two inputs of its track. Matching:
 * <ul>
 *   <li>Minecraft: streams of this game's own process (the node's or its client's process id).</li>
 *   <li>Discord: streams whose app id, binary or name says Discord (the Flatpak shows up as
 *   {@code com.discordapp.Discord}, binary {@code Discord}; its call audio is a "WEBRTC VoiceEngine" client).</li>
 *   <li>Mic: the default source's capture ports, while "Record mic" is on.</li>
 *   <li>Desktop: every other playback stream. Loopbacks and filters (a {@code node.link-group}) are skipped, since
 *   what they play is already counted where it came from.</li>
 * </ul>
 * Only links into the recorder node are ever made or removed; nothing else is touched.
 */
final class PipeWireGraph {
    /** Track numbers: their order (and titles) is {@link SoundFiles#TRACKS}. */
    static final int MINECRAFT = 0, DISCORD = 1, MIC = 2, DESKTOP = 3;

    private final Map<Integer, JsonObject> objects = new HashMap<Integer, JsonObject>();

    /** Reads pw-dump's output (one JSON array per change) until it ends; {@code changed} runs after each array. */
    void follow(java.io.InputStream in, Runnable changed) throws java.io.IOException {
        Reader r = new InputStreamReader(in, "UTF-8");
        JsonReader json = new JsonReader(r);
        json.setLenient(true);
        JsonParser parser = new JsonParser();
        while (true) {
            JsonElement e;
            try {
                if (json.peek() == com.google.gson.stream.JsonToken.END_DOCUMENT) {
                    return;
                }
                e = parser.parse(json);
            } catch (com.google.gson.JsonParseException | IllegalStateException end) {
                return;
            }
            if (e != null && e.isJsonArray()) {
                apply(e.getAsJsonArray());
                changed.run();
            }
        }
    }

    /** One batch: new and changed objects merged in, removed ones ({@code "info": null}) dropped. */
    synchronized void apply(JsonArray batch) {
        for (JsonElement el : batch) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject o = el.getAsJsonObject();
            if (!o.has("id")) {
                continue;
            }
            int id = o.get("id").getAsInt();
            if ((o.has("info") && o.get("info").isJsonNull()) || (o.has("metadata") && o.get("metadata").isJsonNull()
                    && !o.has("type"))) {
                objects.remove(id);
                continue;
            }
            JsonObject old = objects.get(id);
            if (old == null) {
                objects.put(id, o);
                continue;
            }
            for (Map.Entry<String, JsonElement> f : o.entrySet()) {
                if (f.getKey().equals("info") && f.getValue().isJsonObject() && old.has("info") && old.get("info").isJsonObject()) {
                    JsonObject oi = old.getAsJsonObject("info");
                    for (Map.Entry<String, JsonElement> g : f.getValue().getAsJsonObject().entrySet()) {
                        oi.add(g.getKey(), g.getValue());
                    }
                } else {
                    old.add(f.getKey(), f.getValue());
                }
            }
        }
    }

    // ---- reading the graph --------------------------------------------------------------------------------------

    private static String type(JsonObject o) {
        return str(o, "type");
    }

    static JsonObject props(JsonObject o) {
        JsonObject info = o.has("info") && o.get("info").isJsonObject() ? o.getAsJsonObject("info") : null;
        if (info != null && info.has("props") && info.get("props").isJsonObject()) {
            return info.getAsJsonObject("props");
        }
        return o.has("props") && o.get("props").isJsonObject() ? o.getAsJsonObject("props") : new JsonObject();
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o == null ? null : o.get(key);
        return e == null || e.isJsonNull() ? null : e.isJsonPrimitive() ? e.getAsString() : e.toString();
    }

    private static long num(JsonObject o, String key, long fallback) {
        try {
            String s = str(o, key);
            return s == null ? fallback : Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /** The node with this node.name, or -1. */
    synchronized int nodeNamed(String name) {
        for (Map.Entry<Integer, JsonObject> e : objects.entrySet()) {
            JsonObject o = e.getValue();
            if ("PipeWire:Interface:Node".equals(type(o)) && name.equals(str(props(o), "node.name"))) {
                return e.getKey();
            }
        }
        return -1;
    }

    /**
     * The capture latency PipeWire gives for a node's input (its "Latency" param), in ns, with {@code quantum} the
     * graph's current quantum in samples: the quantum part only, which is the recorder's own delay (a stream is
     * handed each cycle's data one cycle late). The rate and ns parts come from devices linked to it (the mic's
     * buffer), which aren't the other tracks' delay. Returns {@code fallback} when the node has none.
     */
    synchronized double inputLatencyNs(int node, int quantum, double fallback) {
        JsonObject o = objects.get(node);
        JsonObject info = o == null || !o.has("info") || !o.get("info").isJsonObject() ? null : o.getAsJsonObject("info");
        JsonObject params = info == null || !info.has("params") || !info.get("params").isJsonObject() ? null : info.getAsJsonObject("params");
        if (params == null || !params.has("Latency") || !params.get("Latency").isJsonArray()) {
            return fallback;
        }
        for (JsonElement el : params.getAsJsonArray("Latency")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject l = el.getAsJsonObject();
            if ("Input".equals(str(l, "direction"))) {
                double q = l.has("minQuantum") ? l.get("minQuantum").getAsDouble() : 0;
                return q * quantum * SoundClock.NS_PER_SAMPLE;
            }
        }
        return fallback;
    }

    /** A wanted link: from an output port to one of the recorder's inputs. */
    static final class Want {
        final int out, in, track;
        final String what;

        Want(int out, int in, int track, String what) {
            this.out = out;
            this.in = in;
            this.track = track;
            this.what = what;
        }

        String key() {
            return out + ">" + in;
        }
    }

    /**
     * The links the recorder node {@code rec} (inputs AUX0..AUX7, two per track) should have now. {@code pid} is this
     * game's process id.
     */
    synchronized List<Want> plan(int rec, long pid, boolean mic) {
        List<Want> out = new ArrayList<Want>();
        Map<String, Integer> inputs = new HashMap<String, Integer>();
        Map<Integer, List<JsonObject>> portsByNode = new HashMap<Integer, List<JsonObject>>();
        String defaultSource = null;
        for (Map.Entry<Integer, JsonObject> e : objects.entrySet()) {
            JsonObject o = e.getValue();
            String t = type(o);
            if ("PipeWire:Interface:Port".equals(t)) {
                JsonObject p = props(o);
                int node = (int) num(p, "node.id", -1);
                if (node == rec && "in".equals(str(p, "port.direction"))) {
                    String ch = str(p, "audio.channel");
                    if (ch != null) {
                        inputs.put(ch, e.getKey());
                    }
                } else if ("out".equals(str(p, "port.direction")) && !"true".equals(str(p, "port.monitor"))) {
                    List<JsonObject> l = portsByNode.get(node);
                    if (l == null) {
                        portsByNode.put(node, l = new ArrayList<JsonObject>());
                    }
                    l.add(p);
                }
            } else if ("PipeWire:Interface:Metadata".equals(t) && "default".equals(str(props(o), "metadata.name"))
                    && o.has("metadata") && o.get("metadata").isJsonArray()) {
                for (JsonElement m : o.getAsJsonArray("metadata")) {
                    JsonObject mo = m.isJsonObject() ? m.getAsJsonObject() : null;
                    if (mo != null && "default.audio.source".equals(str(mo, "key"))) {
                        JsonElement v = mo.get("value");
                        defaultSource = v != null && v.isJsonObject() ? str(v.getAsJsonObject(), "name") : str(mo, "value");
                    }
                }
            }
        }
        if (inputs.size() < SoundFiles.CHANNELS) {
            return out; // the recorder's ports aren't all there yet
        }
        for (Map.Entry<Integer, JsonObject> e : objects.entrySet()) {
            JsonObject o = e.getValue();
            if (!"PipeWire:Interface:Node".equals(type(o)) || e.getKey() == rec) {
                continue;
            }
            JsonObject p = props(o);
            String cls = str(p, "media.class");
            int track;
            if ("Stream/Output/Audio".equals(cls)) {
                if (p.has("node.link-group")) {
                    continue;
                }
                JsonObject client = objects.containsKey((int) num(p, "client.id", -1))
                        ? props(objects.get((int) num(p, "client.id", -1))) : new JsonObject();
                track = isOurs(p, client, pid) ? MINECRAFT : isDiscord(p, client) ? DISCORD : DESKTOP;
            } else if (mic && cls != null && cls.startsWith("Audio/Source") && defaultSource != null
                    && defaultSource.equals(str(p, "node.name"))) {
                track = MIC;
            } else {
                continue;
            }
            List<JsonObject> ports = portsByNode.get(e.getKey());
            if (ports == null) {
                continue;
            }
            String name = describe(p);
            for (JsonObject port : ports) {
                for (int side : sides(str(port, "audio.channel"))) {
                    Integer in = inputs.get("AUX" + (track * 2 + side));
                    if (in != null) {
                        out.add(new Want((int) num(port, "object.id", -1), in, track, name));
                    }
                }
            }
        }
        return out;
    }

    /** The recorder's current links: "out>in" to link id. */
    synchronized Map<String, Integer> linksInto(int rec) {
        Map<String, Integer> out = new LinkedHashMap<String, Integer>();
        for (Map.Entry<Integer, JsonObject> e : objects.entrySet()) {
            JsonObject o = e.getValue();
            if (!"PipeWire:Interface:Link".equals(type(o)) || !o.has("info") || !o.get("info").isJsonObject()) {
                continue;
            }
            JsonObject info = o.getAsJsonObject("info");
            if (num(info, "input-node-id", -1) == rec) {
                out.put(num(info, "output-port-id", -1) + ">" + num(info, "input-port-id", -1), e.getKey());
            }
        }
        return out;
    }

    private static boolean isOurs(JsonObject node, JsonObject client, long pid) {
        for (JsonObject p : new JsonObject[]{node, client}) {
            if (num(p, "application.process.id", -2) == pid || num(p, "pipewire.sec.pid", -2) == pid) {
                // a sandboxed app sees other process ids, but Flatpak apps say so; a pid match from one is chance
                if (str(p, "pipewire.access.portal.app_id") == null) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isDiscord(JsonObject node, JsonObject client) {
        for (JsonObject p : new JsonObject[]{node, client}) {
            for (String key : new String[]{"pipewire.access.portal.app_id", "application.process.binary", "application.name", "application.id"}) {
                String v = str(p, key);
                if (v != null && v.toLowerCase(Locale.ROOT).contains("discord")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** "Spotify (spotify)" and the like, for the log. */
    private static String describe(JsonObject p) {
        String app = str(p, "application.name"), node = str(p, "node.name");
        return (app != null ? app + " " : "") + "(" + node + ")";
    }

    private static final java.util.Set<String> LEFT = new java.util.HashSet<String>(java.util.Arrays.asList(
            "FL", "SL", "RL", "BL", "FLC", "FLW", "FLH", "TFL", "TRL", "TSL", "RLC", "BLC"));
    private static final java.util.Set<String> RIGHT = new java.util.HashSet<String>(java.util.Arrays.asList(
            "FR", "SR", "RR", "BR", "FRC", "FRW", "FRH", "TFR", "TRR", "TSR", "RRC", "BRC"));

    /** Which side(s) of a track a channel goes to: 0 left, 1 right. Mono, centre and the rest go to both; LFE is left out. */
    static int[] sides(String channel) {
        String c = channel == null ? "" : channel.toUpperCase(Locale.ROOT);
        if (c.equals("LFE") || c.equals("LFE2")) {
            return new int[0];
        }
        if (c.startsWith("AUX")) {
            try {
                return new int[]{Integer.parseInt(c.substring(3)) % 2};
            } catch (NumberFormatException e) {
                return new int[]{0, 1};
            }
        }
        return LEFT.contains(c) ? new int[]{0} : RIGHT.contains(c) ? new int[]{1} : new int[]{0, 1};
    }
}
