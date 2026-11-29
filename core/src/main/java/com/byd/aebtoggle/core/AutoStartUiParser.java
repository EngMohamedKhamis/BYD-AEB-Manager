package com.byd.aebtoggle.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser for BYD AppStartManagement ("Disable background Apps") uiautomator dumps.
 *
 * Accepts either full uiautomator XML or newline-separated `<node ...` lines filtered to
 * `package="com.byd.appstartmanagement"`. Read-first design: never recommends a tap unless
 * the row label matches, the switch is checkable, and its current checked state is explicitly
 * legible inside the visible list viewport.
 */
public final class AutoStartUiParser {

    public enum Action {
        ALREADY_ALLOWED,
        NEEDS_TAP,
        STATE_UNREADABLE,
        NEED_SCROLL,
        NOT_LISTED,
        NOT_VISIBLE,
        DUMP_FAILED
    }

    public static final class Decision {
        public final Action action;
        public final int tapX;
        public final int tapY;
        public final int swipeX;
        public final int swipeStartY;
        public final int swipeEndY;
        public final String visibleSignature;

        private Decision(Action action, int tapX, int tapY,
                         int swipeX, int swipeStartY, int swipeEndY, String visibleSignature) {
            this.action = action;
            this.tapX = tapX;
            this.tapY = tapY;
            this.swipeX = swipeX;
            this.swipeStartY = swipeStartY;
            this.swipeEndY = swipeEndY;
            this.visibleSignature = visibleSignature == null ? "" : visibleSignature;
        }

        static Decision of(Action action) {
            return new Decision(action, 0, 0, 0, 0, 0, "");
        }

        static Decision tap(int tapX, int tapY, String sig) {
            return new Decision(Action.NEEDS_TAP, tapX, tapY, 0, 0, 0, sig);
        }

        static Decision scroll(int swipeX, int swipeStartY, int swipeEndY, String sig) {
            return new Decision(Action.NEED_SCROLL, 0, 0, swipeX, swipeStartY, swipeEndY, sig);
        }

        static Decision withSignature(Action action, String sig) {
            return new Decision(action, 0, 0, 0, 0, 0, sig);
        }
    }

    private static final String ID_LIST = "com.byd.appstartmanagement:id/installed_app";
    private static final String ID_NO_APPS = "com.byd.appstartmanagement:id/tv_noappops";
    private static final String ID_TEXT = "com.byd.appstartmanagement:id/text";
    private static final String ID_SWITCH = "com.byd.appstartmanagement:id/select_button";

    private static final Pattern ATTR_PATTERN = Pattern.compile("([A-Za-z0-9_:-]+)=\"([^\"]*)\"");
    private static final Pattern BOUNDS_PATTERN = Pattern.compile("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");

    private static final class Bounds {
        final int x1, y1, x2, y2;

        Bounds(int x1, int y1, int x2, int y2) {
            this.x1 = x1;
            this.y1 = y1;
            this.x2 = x2;
            this.y2 = y2;
        }

        boolean isValid() {
            return x2 > x1 && y2 > y1;
        }

        int centerX() {
            return (x1 + x2) / 2;
        }

        int centerY() {
            return (y1 + y2) / 2;
        }
    }

    private static final class RowText {
        final String text;
        final Bounds bounds;

        RowText(String text, Bounds bounds) {
            this.text = text;
            this.bounds = bounds;
        }
    }

    private static final class RowSwitch {
        final boolean checkable;
        final String checkedRaw;
        final Bounds bounds;

        RowSwitch(boolean checkable, String checkedRaw, Bounds bounds) {
            this.checkable = checkable;
            this.checkedRaw = checkedRaw;
            this.bounds = bounds;
        }
    }

    private AutoStartUiParser() {
    }

    public static Decision evaluate(String dump, String appLabel) {
        if (dump == null || dump.contains("UI_DUMP_FAILED")) {
            return Decision.of(Action.DUMP_FAILED);
        }
        List<Map<String, String>> nodes = parseNodes(dump);
        Bounds listBounds = null;
        boolean hasNoAppsView = false;
        List<RowText> texts = new ArrayList<RowText>();
        List<RowSwitch> switches = new ArrayList<RowSwitch>();

        for (Map<String, String> attrs : nodes) {
            String rid = attrs.get("resource-id");
            if (ID_LIST.equals(rid)) {
                Bounds b = parseBounds(attrs.get("bounds"));
                if (b != null && b.isValid()) listBounds = b;
            } else if (ID_NO_APPS.equals(rid)) {
                hasNoAppsView = true;
            } else if (ID_TEXT.equals(rid)) {
                Bounds b = parseBounds(attrs.get("bounds"));
                String label = attrs.get("text");
                if (label != null) {
                    texts.add(new RowText(label, b));
                }
            } else if (ID_SWITCH.equals(rid)) {
                Bounds b = parseBounds(attrs.get("bounds"));
                boolean checkable = "true".equals(attrs.get("checkable"));
                switches.add(new RowSwitch(checkable, attrs.get("checked"), b));
            }
        }

        if (listBounds == null && !hasNoAppsView) {
            return Decision.of(Action.NOT_VISIBLE);
        }
        if ((listBounds == null && hasNoAppsView) || texts.isEmpty()) {
            return Decision.of(Action.NOT_LISTED);
        }

        String sig = buildSignature(texts);
        int swipeX = listBounds.centerX();
        int height = listBounds.y2 - listBounds.y1;
        int swipeStartY = listBounds.y1 + (height * 85) / 100;
        int swipeEndY = listBounds.y1 + (height * 15) / 100;

        if (appLabel == null || appLabel.isEmpty()) {
            return Decision.withSignature(Action.STATE_UNREADABLE, sig);
        }

        RowText match = null;
        for (RowText t : texts) {
            if (appLabel.equals(t.text)) {
                match = t;
                break;
            }
        }
        if (match == null) {
            return Decision.scroll(swipeX, swipeStartY, swipeEndY, sig);
        }
        if (match.bounds == null || !match.bounds.isValid()) {
            return Decision.withSignature(Action.STATE_UNREADABLE, sig);
        }

        RowSwitch bestSwitch = findBestSwitch(match.bounds, switches);
        if (bestSwitch == null || bestSwitch.bounds == null || !bestSwitch.bounds.isValid()) {
            return Decision.withSignature(Action.STATE_UNREADABLE, sig);
        }

        int tapX = bestSwitch.bounds.centerX();
        int tapY = bestSwitch.bounds.centerY();
        if (tapY < listBounds.y1 + 8 || tapY > listBounds.y2 - 28) {
            return Decision.scroll(swipeX, swipeStartY, swipeEndY, sig);
        }

        if (!bestSwitch.checkable) {
            return Decision.withSignature(Action.STATE_UNREADABLE, sig);
        }
        if ("true".equals(bestSwitch.checkedRaw)) {
            return Decision.tap(tapX, tapY, sig);
        }
        if ("false".equals(bestSwitch.checkedRaw)) {
            return Decision.withSignature(Action.ALREADY_ALLOWED, sig);
        }
        return Decision.withSignature(Action.STATE_UNREADABLE, sig);
    }

    private static RowSwitch findBestSwitch(Bounds rowBounds, List<RowSwitch> switches) {
        RowSwitch best = null;
        int bestOverlap = 0;
        for (RowSwitch sw : switches) {
            if (sw.bounds == null || !sw.bounds.isValid()) continue;
            int overlap = Math.min(rowBounds.y2, sw.bounds.y2) - Math.max(rowBounds.y1, sw.bounds.y1);
            if (overlap > bestOverlap) {
                bestOverlap = overlap;
                best = sw;
            }
        }
        return best;
    }

    private static String buildSignature(List<RowText> texts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < texts.size(); i++) {
            if (i > 0) sb.append('|');
            sb.append(texts.get(i).text);
        }
        return sb.toString();
    }

    private static List<Map<String, String>> parseNodes(String dump) {
        List<Map<String, String>> out = new ArrayList<Map<String, String>>();
        int idx = 0;
        int len = dump.length();
        while (idx < len) {
            int start = dump.indexOf("<node", idx);
            if (start < 0) break;
            int afterTag = start + 5;
            if (afterTag < len && !Character.isWhitespace(dump.charAt(afterTag))) {
                idx = afterTag;
                continue;
            }
            int endGt = dump.indexOf('>', afterTag);
            int endNl = dump.indexOf('\n', afterTag);
            int end;
            if (endGt >= 0 && (endNl < 0 || endGt < endNl)) {
                end = endGt;
            } else if (endNl >= 0) {
                end = endNl;
            } else {
                end = len;
            }
            String chunk = dump.substring(afterTag, end);
            out.add(parseAttributes(chunk));
            idx = end + 1;
        }
        return out.isEmpty() ? Collections.<Map<String, String>>emptyList() : out;
    }

    private static Map<String, String> parseAttributes(String chunk) {
        Map<String, String> attrs = new HashMap<String, String>();
        Matcher m = ATTR_PATTERN.matcher(chunk);
        while (m.find()) {
            attrs.put(m.group(1), unescapeXml(m.group(2)));
        }
        return attrs;
    }

    private static Bounds parseBounds(String raw) {
        if (raw == null) return null;
        Matcher m = BOUNDS_PATTERN.matcher(raw.trim());
        if (!m.matches()) return null;
        try {
            int x1 = Integer.parseInt(m.group(1));
            int y1 = Integer.parseInt(m.group(2));
            int x2 = Integer.parseInt(m.group(3));
            int y2 = Integer.parseInt(m.group(4));
            return new Bounds(x1, y1, x2, y2);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String unescapeXml(String s) {
        if (s == null || s.indexOf('&') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '&') {
                int semi = s.indexOf(';', i + 1);
                if (semi > i + 1 && semi - i <= 10) {
                    String ent = s.substring(i + 1, semi);
                    int code = decodeEntity(ent);
                    if (code >= 0) {
                        sb.append((char) code);
                        i = semi + 1;
                        continue;
                    }
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static int decodeEntity(String ent) {
        if ("amp".equals(ent)) return '&';
        if ("lt".equals(ent)) return '<';
        if ("gt".equals(ent)) return '>';
        if ("quot".equals(ent)) return '"';
        if ("apos".equals(ent)) return '\'';
        if (ent.startsWith("#")) {
            try {
                int cp = (ent.length() > 1 && (ent.charAt(1) == 'x' || ent.charAt(1) == 'X'))
                        ? Integer.parseInt(ent.substring(2), 16)
                        : Integer.parseInt(ent.substring(1), 10);
                if (cp >= 0 && cp <= 0xFFFF) return cp;
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }
        return -1;
    }
}
