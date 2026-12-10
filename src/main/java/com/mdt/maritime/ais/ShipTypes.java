package com.mdt.maritime.ais;

/** AIS gives the kind of ship as a number from 20 to 99; files often keep the number. */
public final class ShipTypes {

    private ShipTypes() {
    }

    /** The kind of ship in words, or the text as given when it is not a known number. */
    public static String describe(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        int code;
        try {
            code = Integer.parseInt(type.strip());
        } catch (NumberFormatException e) {
            return words(type.strip());
        }
        return switch (code / 10) {
            case 2 -> "wing-in-ground craft";
            case 3 -> switch (code) {
                case 30 -> "fishing boat";
                case 31, 32 -> "towing vessel";
                case 33 -> "dredger";
                case 34 -> "diving vessel";
                case 35 -> "military ship";
                case 36 -> "sailing boat";
                case 37 -> "pleasure craft";
                default -> null;
            };
            case 4 -> "high-speed craft";
            case 5 -> switch (code) {
                case 50 -> "pilot boat";
                case 51 -> "search and rescue vessel";
                case 52 -> "tug";
                case 53 -> "port tender";
                case 55 -> "law enforcement vessel";
                case 58 -> "medical transport";
                default -> null;
            };
            case 6 -> "passenger ship";
            case 7 -> "cargo ship";
            case 8 -> "tanker";
            case 9 -> "other ship";
            default -> null;
        };
    }

    /** Files such as the Danish Maritime Authority's give the kind in words: "Cargo", "Tanker", "Pleasure". */
    private static String words(String type) {
        return switch (type.toLowerCase(java.util.Locale.ROOT)) {
            case "cargo" -> "cargo ship";
            case "tanker" -> "tanker";
            case "passenger" -> "passenger ship";
            case "fishing" -> "fishing boat";
            case "tug" -> "tug";
            case "towing", "towing long/wide" -> "towing vessel";
            case "pilot" -> "pilot boat";
            case "sar" -> "search and rescue vessel";
            case "sailing" -> "sailing boat";
            case "pleasure" -> "pleasure craft";
            case "military" -> "military ship";
            case "law enforcement" -> "law enforcement vessel";
            case "dredging" -> "dredger";
            case "diving" -> "diving vessel";
            case "hsc" -> "high-speed craft";
            case "port tender" -> "port tender";
            case "anti-pollution" -> "anti-pollution vessel";
            case "medical" -> "medical transport";
            case "wig" -> "wing-in-ground craft";
            case "undefined", "other", "reserved", "spare 1", "spare 2", "not party to conflict" -> null;
            default -> type;
        };
    }
}
