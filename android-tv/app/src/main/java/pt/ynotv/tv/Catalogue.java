package pt.ynotv.tv;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Build once on import. Browsing a group does not scan or duplicate the channel list. */
final class Catalogue {
    static final int ALL = 0, FAVORITES = 1, HISTORY = 2;
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    final List<String> categories = new ArrayList<>();
    final List<List<Channel>> groups = new ArrayList<>();
    final Set<String> tvgIds = new HashSet<>();
    final Set<String> portalIds = new HashSet<>();
    private static final class Entry {
        final int number;
        final String key;
        volatile String words;

        Entry(int number, String key) {
            this.number = number;
            this.key = key;
        }
    }

    private final Map<Channel, Entry> entries;
    private final Map<String, Channel> byKey = new HashMap<>();
    /** The provider's list as imported, without the viewer's changes. */
    List<Channel> raw;
    private final Map<String, String> originalGroups = new HashMap<>();

    static String id(MessageDigest sha, Channel c) {
        return hash(sha, c.isPortal() ? "portal:" + c.portalId : c.url);
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static Catalogue of(List<Channel> raw, Overrides changes) {
        MessageDigest sha = digest();
        List<Channel> shown = new ArrayList<>(raw.size());
        Map<String, List<Integer>> places = new LinkedHashMap<>();
        Map<String, String> originals = new HashMap<>();
        Map<Channel, String> ids = new IdentityHashMap<>();
        for (Channel c : raw) {
            String id = id(sha, c);
            if (changes.hidden(id)) continue;
            String original = changes.groupOf(id, category(c));
            String group = changes.groupName(original);
            String name = changes.name(id, c.name);
            Channel next = name.equals(c.name) && group.equals(c.group) ? c : c.with(name, group);
            originals.put(group, original);
            ids.put(next, id);
            if (!places.containsKey(original)) places.put(original, new ArrayList<>());
            places.get(original).add(shown.size());
            shown.add(next);
        }
        for (Map.Entry<String, List<Integer>> entry : places.entrySet()) {
            List<String> order = changes.order(entry.getKey());
            if (order.isEmpty()) continue;
            Map<String, Integer> rank = new HashMap<>();
            for (int i = 0; i < order.size(); i++) rank.put(order.get(i), i);
            List<Channel> members = new ArrayList<>();
            for (int at : entry.getValue()) members.add(shown.get(at));
            java.util.Collections.sort(members, (a, b) -> Integer.compare(
                    rank.getOrDefault(ids.get(a), Integer.MAX_VALUE), rank.getOrDefault(ids.get(b), Integer.MAX_VALUE)));
            for (int i = 0; i < members.size(); i++) shown.set(entry.getValue().get(i), members.get(i));
        }
        Catalogue result = new Catalogue(shown);
        result.raw = raw;
        result.originalGroups.putAll(originals);
        return result;
    }

    /** The provider's name for a group that may have been renamed. */
    String originalGroup(String shown) {
        String original = originalGroups.get(shown);
        return original == null ? shown : original;
    }

    Channel find(String id) { return byKey.get(id); }

    Catalogue(List<Channel> channels) {
        entries = new IdentityHashMap<>(channels.size());
        raw = channels;
        categories.add("All channels");
        categories.add("Favorites");
        categories.add("Recently watched");
        groups.add(channels);
        groups.add(new ArrayList<>());
        groups.add(new ArrayList<>());
        Map<String, List<Channel>> grouped = new LinkedHashMap<>();
        MessageDigest sha = digest();
        for (Channel c : channels) {
            if (!c.tvgId.isEmpty()) tvgIds.add(c.tvgId);
            if (c.isPortal()) portalIds.add(c.portalId);
            String group = category(c);
            if (!grouped.containsKey(group)) grouped.put(group, new ArrayList<>());
            grouped.get(group).add(c);
            // No provider URL or username goes into the favorites/history preferences.
            String id = id(sha, c);
            entries.put(c, new Entry(entries.size() + 1, id));
            byKey.put(id, c);
        }
        categories.addAll(grouped.keySet());
        groups.addAll(grouped.values());
    }

    private static String hash(MessageDigest sha, String url) {
        byte[] digest = sha.digest(url.getBytes(StandardCharsets.UTF_8));
        char[] result = new char[32];
        for (int i = 0; i < result.length; i++) {
            int b = digest[i / 2] & 255;
            result[i] = Character.forDigit(i % 2 == 0 ? b >> 4 : b & 15, 16);
        }
        return new String(result);
    }

    int number(Channel channel) { return entries.get(channel).number; }
    String key(Channel channel) {
        Entry entry = entries.get(channel);
        return entry == null ? null : entry.key;
    }

    // Searches run on the search worker. A viewer who only navigates channels
    // never pays for a second, normalized copy of every name and group.
    private String words(Channel channel) {
        Entry entry = entries.get(channel);
        String text = entry.words;
        if (text == null) {
            text = normalize(channel.name + " " + category(channel));
            entry.words = text;
        }
        return text;
    }
    static String category(Channel channel) { return channel.group.isEmpty() ? "Ungrouped" : channel.group; }

    List<Channel> select(int group, Iterable<String> favorites, Iterable<String> recent) {
        if (group != FAVORITES && group != HISTORY) return groups.get(group);
        List<Channel> result = new ArrayList<>();
        for (String id : group == FAVORITES ? favorites : recent) {
            Channel channel = byKey.get(id);
            if (channel != null) result.add(channel);
        }
        if (group == FAVORITES) java.util.Collections.sort(result,
                (a,b) -> Integer.compare(number(a), number(b)));
        return result;
    }

    private static String normalize(String s) {
        return MARKS.matcher(Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD))
                .replaceAll("");
    }

    List<Channel> search(String query) {
        List<Channel> matches = new ArrayList<>();
        String[] parts = normalize(query.trim()).split("\\s+");
        outer: for (Channel channel : groups.get(ALL)) {
            if (Thread.currentThread().isInterrupted()) break;
            String name = words(channel);
            for (String part : parts) if (!name.contains(part)) continue outer;
            matches.add(channel);
        }
        return matches;
    }

    /** Prefer a matching program at kickoff, then suggest networks named by the sports feed. */
    List<Channel> matches(SportsEvent event, Guide guide) {
        List<Channel> programs = new ArrayList<>(), networks = new ArrayList<>();
        String home = normalize(event.home), away = normalize(event.away);
        String eventName = normalize(event.name);
        List<String> names = new ArrayList<>();
        for (String network : event.networks) {
            String name = normalize(network);
            if (name.length() >= 3) names.add(name);
        }
        for (Channel channel : groups.get(ALL)) {
            if (Thread.currentThread().isInterrupted()) break;
            Guide.Show program = guide.current(guide.key(channel), event.startMillis);
            if (program != null) {
                String title = normalize(program.title);
                if (containsName(title, eventName) || (containsName(title, home) && containsName(title, away))) {
                    programs.add(channel);
                    continue;
                }
            }
            if (names.isEmpty()) continue;
            String indexed = words(channel);
            for (String name : names) {
                if (indexed.contains(name) && containsName(normalize(channel.name), name)) {
                    networks.add(channel);
                    break;
                }
            }
        }
        programs.addAll(networks);
        return programs;
    }

    private static boolean containsName(String title, String name) {
        if (name.length() < 2) return false;
        int pos = 0;
        while ((pos = title.indexOf(name, pos)) >= 0) {
            int after = pos + name.length();
            if ((pos == 0 || !Character.isLetterOrDigit(title.charAt(pos - 1)))
                    && (after == title.length() || !Character.isLetterOrDigit(title.charAt(after)))) return true;
            pos = after;
        }
        return false;
    }

    static String xtream(String host, String user, String password, boolean guide) {
        if (!Feeds.validUrl(host) || user.isEmpty() || password.isEmpty()) return "";
        URI uri = URI.create(host);
        if (uri.getQuery() != null || uri.getFragment() != null || uri.getUserInfo() != null) return "";
        String prefix = host.endsWith("/") ? host : host + "/";
        try {
            return prefix + (guide ? "xmltv.php" : "get.php") +
                    "?username=" + URLEncoder.encode(user, "UTF-8") +
                    "&password=" + URLEncoder.encode(password, "UTF-8") +
                    (guide ? "" : "&type=m3u_plus&output=ts");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new AssertionError(e);
        }
    }
}
