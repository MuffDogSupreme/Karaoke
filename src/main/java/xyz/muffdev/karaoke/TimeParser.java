package xyz.muffev.karaoke;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TimeParser {

    private static final Pattern TIME_PATTERN = Pattern.compile("(\\d+)\\s*(h|hr|hour|m|min|minute|s|sec|second)s?", Pattern.CASE_INSENSITIVE);

    public static long parseToTicks(String input) {
        if (input == null || input.isEmpty()) {
            return 0;
        }

        long totalTicks = 0;
        Matcher matcher = TIME_PATTERN.matcher(input);
        boolean found = false;

        while (matcher.find()) {
            found = true;
            long value = Long.parseLong(matcher.group(1));
            String unit = matcher.group(2).toLowerCase();

            switch (unit) {
                case "s", "sec", "second" -> totalTicks += value * 20;
                case "m", "min", "minute" -> totalTicks += value * 1200;
                case "h", "hr", "hour" -> totalTicks += value * 72000;
            }
        }

        return found ? totalTicks : 0;
    }

    public static String formatWithGoldNumbers(String input, String baseColor) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        return input.replaceAll("(\\d+)", "§6$1" + baseColor);
    }
}