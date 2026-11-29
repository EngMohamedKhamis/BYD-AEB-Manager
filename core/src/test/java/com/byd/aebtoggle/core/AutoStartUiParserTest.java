package com.byd.aebtoggle.core;

/** Tests pure parsing and safety rules for BYD AppStartManagement uiautomator dumps. */
final class AutoStartUiParserTest {
    private AutoStartUiParserTest() {
    }

    private static String listHeader(int top, int bottom) {
        return "<node resource-id=\"com.byd.appstartmanagement:id/installed_app\" bounds=\"[100," + top + "][616," + bottom + "]\">\n";
    }

    private static String row(String text, int y1, int y2, boolean checkable, String checked) {
        return "<node resource-id=\"com.byd.appstartmanagement:id/text\" text=\"" + text + "\" bounds=\"[186," + y1 + "][400," + y2 + "]\" />\n"
                + "<node resource-id=\"com.byd.appstartmanagement:id/select_button\" checkable=\"" + checkable + "\""
                + (checked == null ? "" : " checked=\"" + checked + "\"")
                + " bounds=\"[488," + y1 + "][560," + y2 + "]\" />\n";
    }

    static void run() {
        T.section("AutoStartUiParser: dump evaluation and safety guards");

        AutoStartUiParser.Decision allowed = AutoStartUiParser.evaluate(
                listHeader(100, 600) + row("AEB Manager", 120, 190, true, "false"),
                "AEB Manager");
        T.eq("already OFF = ALREADY_ALLOWED", AutoStartUiParser.Action.ALREADY_ALLOWED, allowed.action);

        AutoStartUiParser.Decision needsTap = AutoStartUiParser.evaluate(
                listHeader(100, 600) + row("AEB Manager", 200, 270, true, "true"),
                "AEB Manager");
        T.eq("checked ON = NEEDS_TAP", AutoStartUiParser.Action.NEEDS_TAP, needsTap.action);
        T.eq("tapX center", Integer.valueOf(524), Integer.valueOf(needsTap.tapX));
        T.eq("tapY center", Integer.valueOf(235), Integer.valueOf(needsTap.tapY));

        // Filtered output from `tr '>' '\n' | grep 'package="com.byd.appstartmanagement"'` lacks closing '>'
        AutoStartUiParser.Decision trFiltered = AutoStartUiParser.evaluate(
                "<node package=\"com.byd.appstartmanagement\" resource-id=\"com.byd.appstartmanagement:id/installed_app\" bounds=\"[100,100][616,600]\"\n"
                        + "<node package=\"com.byd.appstartmanagement\" resource-id=\"com.byd.appstartmanagement:id/text\" text=\"AEB &amp; Manager\" bounds=\"[186,200][400,270]\"\n"
                        + "<node package=\"com.byd.appstartmanagement\" resource-id=\"com.byd.appstartmanagement:id/select_button\" checkable=\"true\" checked=\"true\" bounds=\"[488,200][560,270]\"",
                "AEB & Manager");
        T.eq("tr-filtered lines + XML entity unescaped", AutoStartUiParser.Action.NEEDS_TAP, trFiltered.action);

        AutoStartUiParser.Decision nonCheckable = AutoStartUiParser.evaluate(
                listHeader(100, 600) + row("AEB Manager", 200, 270, false, "true"),
                "AEB Manager");
        T.eq("non-checkable BydSwitch -> STATE_UNREADABLE (never blind tap)",
                AutoStartUiParser.Action.STATE_UNREADABLE, nonCheckable.action);

        AutoStartUiParser.Decision bottomMasked = AutoStartUiParser.evaluate(
                listHeader(100, 600) + row("AEB Manager", 560, 620, true, "true"),
                "AEB Manager");
        T.eq("switch overlapping bottom mask (tapY=590 > 600-28) -> NEED_SCROLL",
                AutoStartUiParser.Action.NEED_SCROLL, bottomMasked.action);

        AutoStartUiParser.Decision scroll = AutoStartUiParser.evaluate(
                listHeader(100, 500) + row("Maps", 120, 190, true, "false") + row("Music", 200, 270, true, "true"),
                "AEB Manager");
        T.eq("missing row -> NEED_SCROLL", AutoStartUiParser.Action.NEED_SCROLL, scroll.action);
        T.eq("visible signature", "Maps|Music", scroll.visibleSignature);
        T.eq("swipeX", Integer.valueOf(358), Integer.valueOf(scroll.swipeX));
        T.eq("swipeStartY", Integer.valueOf(440), Integer.valueOf(scroll.swipeStartY));
        T.eq("swipeEndY", Integer.valueOf(160), Integer.valueOf(scroll.swipeEndY));

        AutoStartUiParser.Decision noApps = AutoStartUiParser.evaluate(
                "<node resource-id=\"com.byd.appstartmanagement:id/tv_noappops\" text=\"No background startup item\" bounds=\"[100,200][500,260]\" />",
                "AEB Manager");
        T.eq("empty startup view -> NOT_LISTED", AutoStartUiParser.Action.NOT_LISTED, noApps.action);

        AutoStartUiParser.Decision otherWindow = AutoStartUiParser.evaluate(
                "<node package=\"com.android.settings\" resource-id=\"android:id/list\" bounds=\"[0,0][1000,600]\" />",
                "AEB Manager");
        T.eq("unrelated window -> NOT_VISIBLE", AutoStartUiParser.Action.NOT_VISIBLE, otherWindow.action);

        T.eq("dump failed marker -> DUMP_FAILED",
                AutoStartUiParser.Action.DUMP_FAILED, AutoStartUiParser.evaluate("UI_DUMP_FAILED", "AEB Manager").action);
        T.eq("null -> DUMP_FAILED",
                AutoStartUiParser.Action.DUMP_FAILED, AutoStartUiParser.evaluate(null, "AEB Manager").action);
    }
}
