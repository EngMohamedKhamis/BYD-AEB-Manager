package com.byd.aebtoggle.core;

final class ParcelParserTest {
    private ParcelParserTest() {
    }

    static void run() {
        T.section("ParcelParser: replies that must be understood");
        T.eq("OFF", Aeb.OFF, ParcelParser.parseRead("Result: Parcel(00000000 00000000   '........')"));
        T.eq("ON", Aeb.ON, ParcelParser.parseRead("Result: Parcel(00000000 00000001   '........')"));
        T.eq("hex letters are parsed (0x0A is neither 0 nor 1)", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(00000000 0000000A   '........')"));
        T.eq("lower case hex letters are parsed too", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(00000000 0000000a   '........')"));
        T.eq("CRLF and blank lines around", Aeb.OFF,
                ParcelParser.parseRead("\r\n\r\nResult: Parcel(00000000 00000000   '........')\r\n\r\n"));
        T.eq("text before the result line is ignored", Aeb.ON,
                ParcelParser.parseRead("WARNING: something\nResult: Parcel(00000000 00000001   '........')\n"));
        T.eq("dump containing parentheses (the last ')' closes the parcel)", Aeb.ON,
                ParcelParser.parseRead("Result: Parcel(00000000 00000001   '..(.)...')"));
        T.eq("dump with a space inside", Aeb.OFF,
                ParcelParser.parseRead("Result: Parcel(00000000 00000000   '.... ....')"));
        T.eq("no dump at all", Aeb.ON, ParcelParser.parseRead("Result: Parcel(00000000 00000001)"));

        T.section("ParcelParser: replies that must be rejected (UNKNOWN)");
        T.eq("null", Aeb.UNKNOWN, ParcelParser.parseRead(null));
        T.eq("empty", Aeb.UNKNOWN, ParcelParser.parseRead(""));
        T.eq("nonzero status (exception code)", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(ffffffff 00000001   '........')"));
        T.eq("value 2", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(00000000 00000002   '........')"));
        T.eq("value ffffffff", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(00000000 ffffffff   '........')"));
        T.eq("one word only", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(00000000   '....')"));
        T.eq("three words (old parser accepted this)", Aeb.UNKNOWN,
                ParcelParser.parseRead("Result: Parcel(00000000 00000001 00000002   '............')"));
        T.eq("junk after the words (old parser accepted this)", Aeb.UNKNOWN,
                ParcelParser.parseRead("Result: Parcel(00000000 00000001 garbage)"));
        T.eq("two result lines, same value", Aeb.UNKNOWN,
                ParcelParser.parseRead("Result: Parcel(00000000 00000001 '........')\nResult: Parcel(00000000 00000001 '........')"));
        T.eq("two result lines, contradictory (old parser took the first)", Aeb.UNKNOWN,
                ParcelParser.parseRead("Result: Parcel(00000000 00000001 '........')\nResult: Parcel(00000000 00000000 '........')"));
        T.eq("bare 00000000 is not a reply (old queryAebStatus accepted it)", Aeb.UNKNOWN, ParcelParser.parseRead("00000000"));
        T.eq("bare 00000001", Aeb.UNKNOWN, ParcelParser.parseRead("00000001"));
        T.eq("multi-line parcel is not supported (same as before)", Aeb.UNKNOWN,
                ParcelParser.parseRead("Result: Parcel(\n  0x00000000: 00000000 00000001 '........')"));
        T.eq("error text", Aeb.UNKNOWN, ParcelParser.parseRead("Error: service 'autoservice' not found"));
        T.eq("short word", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(0000000 00000001 '.......')"));
        T.eq("non hex word", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(0000000g 00000001 '.......')"));
        T.eq("empty parcel", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel()"));
        T.eq("NULL parcel", Aeb.UNKNOWN, ParcelParser.parseRead("Result: Parcel(NULL)"));

        T.section("ParcelParser: isStatusOk (first word is the exception code)");
        T.isTrue("status only", ParcelParser.isStatusOk("Result: Parcel(00000000    '....')"));
        T.isTrue("status plus value", ParcelParser.isStatusOk("Result: Parcel(00000000 00000000   '........')"));
        T.isTrue("nonzero is not ok", !ParcelParser.isStatusOk("Result: Parcel(00000001    '....')"));
        T.isTrue("garbage is not ok", !ParcelParser.isStatusOk("nope"));
        T.isTrue("null is not ok", !ParcelParser.isStatusOk(null));

        T.section("ParcelParser: PowerLevel & combined read");
        T.eq("power OFF", PowerLevel.OFF, ParcelParser.parsePowerLevel("Result: Parcel(00000000 00000000   '........')"));
        T.eq("power ACC", PowerLevel.ACC, ParcelParser.parsePowerLevel("Result: Parcel(00000000 00000001   '........')"));
        T.eq("power ON", PowerLevel.ON, ParcelParser.parsePowerLevel("Result: Parcel(00000000 00000002   '........')"));
        T.eq("power OK", PowerLevel.OK, ParcelParser.parsePowerLevel("Result: Parcel(00000000 00000003   '........')"));
        T.eq("power FAKE_OK", PowerLevel.FAKE_OK, ParcelParser.parsePowerLevel("Result: Parcel(00000000 00000004   '........')"));
        T.eq("power INVALID 255", PowerLevel.UNKNOWN, ParcelParser.parsePowerLevel("Result: Parcel(00000000 000000ff   '........')"));
        T.eq("power error ffffd8e5", PowerLevel.UNKNOWN, ParcelParser.parsePowerLevel("Result: Parcel(ffffd8e5   '....')"));
        T.eq("power null", PowerLevel.UNKNOWN, ParcelParser.parsePowerLevel(null));

        T.eq("combined ON + OFF",
                new ParcelParser.CombinedRead(PowerLevel.ON, Aeb.OFF),
                ParcelParser.parseCombinedRead(
                        "Result: Parcel(00000000 00000002   '........')\n---AEB---\nResult: Parcel(00000000 00000000   '........')"));
        T.eq("combined broken left keeps valid right AEB ON",
                new ParcelParser.CombinedRead(PowerLevel.UNKNOWN, Aeb.ON),
                ParcelParser.parseCombinedRead(
                        "Error: failed\n---AEB---\nResult: Parcel(00000000 00000001   '........')"));
        T.eq("combined broken right leaves UNKNOWN power when marker missing",
                new ParcelParser.CombinedRead(PowerLevel.UNKNOWN, Aeb.OFF),
                ParcelParser.parseCombinedRead("Result: Parcel(00000000 00000000   '........')"));
        T.eq("combined trailing empty after separator does not misread power 0 as AEB OFF",
                new ParcelParser.CombinedRead(PowerLevel.OFF, Aeb.UNKNOWN),
                ParcelParser.parseCombinedRead("Result: Parcel(00000000 00000000   '........')\n---AEB---\n"));
        T.eq("combined duplicate separator is UNKNOWN",
                new ParcelParser.CombinedRead(PowerLevel.UNKNOWN, Aeb.UNKNOWN),
                ParcelParser.parseCombinedRead("---AEB---\n---AEB---"));

        T.isTrue("OFF -> ON is power-up", PowerLevel.OFF.isPowerUpTo(PowerLevel.ON));
        T.isTrue("OFF -> OK is power-up", PowerLevel.OFF.isPowerUpTo(PowerLevel.OK));
        T.isTrue("FAKE_OK -> ON is power-up", PowerLevel.FAKE_OK.isPowerUpTo(PowerLevel.ON));
        T.isTrue("FAKE_OK -> OK is power-up", PowerLevel.FAKE_OK.isPowerUpTo(PowerLevel.OK));
        T.isTrue("ACC -> ON is power-up", PowerLevel.ACC.isPowerUpTo(PowerLevel.ON));
        T.isTrue("EV ON -> OK is power-up", PowerLevel.ON.isPowerUpTo(PowerLevel.OK));
        T.isTrue("UNKNOWN -> ON is not power-up", !PowerLevel.UNKNOWN.isPowerUpTo(PowerLevel.ON));
        T.isTrue("UNKNOWN -> OK is not power-up", !PowerLevel.UNKNOWN.isPowerUpTo(PowerLevel.OK));
        T.isTrue("ON -> UNKNOWN is not power-up", !PowerLevel.ON.isPowerUpTo(PowerLevel.UNKNOWN));
        T.isTrue("ON -> null is not power-up", !PowerLevel.ON.isPowerUpTo(null));
        T.isTrue("OFF -> FAKE_OK is not power-up", !PowerLevel.OFF.isPowerUpTo(PowerLevel.FAKE_OK));
        T.isTrue("ON -> ON is not power-up", !PowerLevel.ON.isPowerUpTo(PowerLevel.ON));
        T.isTrue("OK -> OK is not power-up", !PowerLevel.OK.isPowerUpTo(PowerLevel.OK));
        T.isTrue("OK -> ON is not power-up", !PowerLevel.OK.isPowerUpTo(PowerLevel.ON));
        T.isTrue("OK -> OFF is not power-up", !PowerLevel.OK.isPowerUpTo(PowerLevel.OFF));
        T.isTrue("ON -> OFF is not power-up", !PowerLevel.ON.isPowerUpTo(PowerLevel.OFF));
    }
}
