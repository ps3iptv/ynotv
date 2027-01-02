package pt.ynotv.tv;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** XMLTV or Stalker programs on air at import time and starting in the following 12 hours. */
public final class Guide {
    private static final long WINDOW_MS = 12L * 60 * 60 * 1000;
    private static final int MAX_SHOWS = 65_536;
    private static final int MAX_TITLE = 192;
    private static final int MAX_TITLE_CHARS = 3 * 1024 * 1024;
    private static final Pattern TIME = Pattern.compile(
            "(\\d{4})(\\d{2})(\\d{2})(\\d{2})(\\d{2})(\\d{2})?\\s*"
                    + "(?:Z|UTC|GMT|([+-])(\\d{2}):?(\\d{2}))?");

    public static final class Show {
        public final String title;
        public final long start;
        public final long end;
        private Show previousLonger;
        String about = "";

        private Show(String title, long start, long end) {
            this.title = title;
            this.start = start;
            this.end = end;
        }
    }

    private final Map<String, List<Show>> schedules = new HashMap<>();

    private final boolean portal;

    private Guide(boolean portal) { this.portal = portal; }

    String key(Channel c) { return portal ? c.portalId : c.tvgId; }

    boolean isEmpty() { return schedules.isEmpty(); }

    static final class Builder {
        private final Guide result;
        // Bounded per-import cache. Repeated titles across regional channels
        // share storage. Hash collisions simply replace the cached value.
        private final String[] titles = new String[1024];
        private final long now;
        private int count, totalChars;

        Builder(boolean portal, long now) {
            result = new Guide(portal);
            this.now = now;
        }

        void add(String channel, String title, long start, long end) throws IOException {
            add(channel, title, start, end, "");
        }

        private int aboutChars;

        void add(String channel, String title, long start, long end, String about) throws IOException {
            if (title.isEmpty() || start <= 0 || end <= start || end <= now || start >= now + WINDOW_MS) return;
            if (title.length() > MAX_TITLE) title = title.substring(0, MAX_TITLE);
            totalChars += title.length();
            if (++count > MAX_SHOWS || totalChars > MAX_TITLE_CHARS) throw new IOException("Guide is too large.");
            int slot = title.hashCode() & (titles.length - 1);
            if (title.equals(titles[slot])) title = titles[slot];
            else titles[slot] = title;
            List<Show> shows = result.schedules.get(channel);
            if (shows == null) {
                shows = new ArrayList<>();
                result.schedules.put(channel, shows);
            }
            Show show = new Show(title, start, end);
            // Descriptions are kept within a fixed budget so large guides stay small.
            if (about != null && !about.isEmpty() && aboutChars < MAX_TITLE_CHARS) {
                show.about = about.length() > 240 ? about.substring(0, 240) : about;
                aboutChars += show.about.length();
            }
            shows.add(show);
        }

        Guide build() throws IOException {
            result.indexSchedules();
            return result;
        }
    }

    public static Guide empty() {
        return new Guide(false);
    }

    public Show current(String tvgId, long nowMillis) {
        List<Show> shows = schedules.get(tvgId);
        if (shows == null) return null;
        int i = firstAfter(shows, nowMillis) - 1;
        Show show = i < 0 ? null : shows.get(i);
        while (show != null && show.end <= nowMillis) show = show.previousLonger;
        return show;
    }

    public Show next(String tvgId, long nowMillis) {
        List<Show> shows = schedules.get(tvgId);
        if (shows == null) return null;
        int i = firstAfter(shows, nowMillis);
        return i < shows.size() ? shows.get(i) : null;
    }

    /** Programmes that overlap the period, in start order. */
    java.util.List<Show> between(String channel, long from, long to) {
        List<Show> result = new ArrayList<>();
        List<Show> shows = schedules.get(channel);
        if (shows == null) return result;
        for (Show show : shows) if (show.end > from && show.start < to) result.add(show);
        return result;
    }

    private static int firstAfter(List<Show> shows, long now) {
        int low = 0, high = shows.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (shows.get(mid).start <= now) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    /** Caller supplies a bounded, decompressed stream and remains responsible for closing it. */
    public static Guide parse(InputStream input, Set<String> tvgIds, long nowMillis) throws IOException {
        checkInterrupted();
        try {
            XmlPullParser xml = XmlPullParserFactory.newInstance().newPullParser();
            if (xml.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) {
                throw new IOException("Unsafe XML parser configuration.");
            }
            xml.setInput(input, null);
            return read(xml, tvgIds, nowMillis);
        } catch (XmlPullParserException | IllegalArgumentException e) {
            throw new IOException("Invalid XMLTV file.", e);
        }
    }

    private static Guide read(XmlPullParser xml, Set<String> ids, long now)
            throws IOException, XmlPullParserException {
        Builder builder = new Builder(false, now);
        Calendar calendar = new GregorianCalendar(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        calendar.setLenient(false);
        boolean rootSeen = false, rootClosed = false;
        String channel = null;
        long start = 0, end = 0;
        StringBuilder title = new StringBuilder();
        boolean inTitle = false, inAbout = false;
        StringBuilder about = new StringBuilder();

        // nextToken exposes declarations and unresolved entity references that next() can skip.
        while (true) {
            checkInterrupted();
            int token = xml.nextToken();
            int depth = xml.getDepth();
            if (token == XmlPullParser.END_DOCUMENT) break;
            if (depth > 32 || token == XmlPullParser.DOCDECL ||
                    (token == XmlPullParser.ENTITY_REF && xml.getText() == null)) {
                throw new IOException("Unsupported XML in the guide.");
            }
            if (token == XmlPullParser.START_TAG) {
                if (depth == 1) {
                    if (rootSeen || !"tv".equals(xml.getName())) {
                        throw new IOException("Expected an XMLTV guide.");
                    }
                    rootSeen = true;
                } else if (depth == 2 && "programme".equals(xml.getName())) {
                    String id = xml.getAttributeValue(null, "channel");
                    if (id == null || id.isEmpty() || !ids.contains(id)) continue;
                    start = timestamp(xml.getAttributeValue(null, "start"), calendar);
                    end = timestamp(xml.getAttributeValue(null, "stop"), calendar);
                    if (start == Long.MIN_VALUE || end <= start || end <= now || start >= now + WINDOW_MS) {
                        continue;
                    }
                    channel = id;
                    title.setLength(0);
                    about.setLength(0);
                } else if (depth == 3 && channel != null && "title".equals(xml.getName())) {
                    inTitle = title.length() == 0;
                } else if (depth == 3 && channel != null && "desc".equals(xml.getName())) {
                    inAbout = about.length() == 0;
                }
            } else if (token == XmlPullParser.END_TAG) {
                if (depth == 1) rootClosed = true;
                if (depth == 3) inTitle = inAbout = false;
                if (depth == 2 && channel != null) {
                    builder.add(channel, title.toString().trim(), start, end, about.toString().trim());
                    channel = null;
                }
            } else if (inAbout && about.length() < 240 &&
                    (token == XmlPullParser.TEXT || token == XmlPullParser.CDSECT ||
                            token == XmlPullParser.ENTITY_REF)) {
                about.append(xml.getText());
            } else if (inTitle && title.length() < MAX_TITLE &&
                    (token == XmlPullParser.TEXT || token == XmlPullParser.CDSECT ||
                            token == XmlPullParser.ENTITY_REF)) {
                String part = xml.getText();
                title.append(part, 0, Math.min(part.length(), MAX_TITLE - title.length()));
            }
        }
        if (!rootClosed) throw new IOException("Incomplete XMLTV guide.");
        return builder.build();
    }

    private void indexSchedules() throws IOException {
        for (List<Show> shows : schedules.values()) {
            checkInterrupted();
            Collections.sort(shows, (a, b) -> Long.compare(a.start, b.start));
            // Some feeds insert short bulletins inside a show. Keep only the links
            // needed to resume it, skipping earlier shows that have already ended.
            Show previous = null;
            for (Show show : shows) {
                while (previous != null && previous.end <= show.end) previous = previous.previousLonger;
                show.previousLonger = previous;
                previous = show;
            }
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Guide cancelled.");
    }

    // XMLTV timestamps omit seconds in some feeds. With no explicit zone the time is UTC.
    private static long timestamp(String raw, Calendar calendar) {
        if (raw == null) return Long.MIN_VALUE;
        Matcher m = TIME.matcher(raw.trim());
        if (!m.matches()) return Long.MIN_VALUE;
        int offsetMinutes = 0;
        if (m.group(7) != null) {
            int hours = Integer.parseInt(m.group(8));
            int minutes = Integer.parseInt(m.group(9));
            if (hours > 23 || minutes > 59) return Long.MIN_VALUE;
            offsetMinutes = (hours * 60 + minutes) * ("-".equals(m.group(7)) ? -1 : 1);
        }
        calendar.clear();
        calendar.set(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)) - 1,
                Integer.parseInt(m.group(3)), Integer.parseInt(m.group(4)),
                Integer.parseInt(m.group(5)), m.group(6) == null ? 0 : Integer.parseInt(m.group(6)));
        try {
            return calendar.getTimeInMillis() - offsetMinutes * 60_000L;
        } catch (IllegalArgumentException invalidDate) {
            return Long.MIN_VALUE;
        }
    }
}
