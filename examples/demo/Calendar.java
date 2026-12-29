package demo;

/** Date computations with enums, tables and switches. */
public final class Calendar {

    /** Seasons of the northern hemisphere. */
    public enum Season { WINTER, SPRING, SUMMER, AUTUMN }

    private static final int[] DAYS_BEFORE_MONTH =
            {0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334};

    private Calendar() {}

    /** Bug: the month is documented as 1 to 12, but 12 is not rejected and used as an index. */
    public static int dayOfYear(int year, int month, int day) {
        if (month < 0 || month > 12 || day < 1 || day > 31) {
            throw new IllegalArgumentException("invalid date");
        }
        int result = DAYS_BEFORE_MONTH[month] + day;
        return month > 1 && isLeapYear(year) ? result + 1 : result;
    }

    public static boolean isLeapYear(int year) {
        return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    }

    /** Correct: every month from 1 to 12 has a season. */
    public static int temperature(int month) {
        if (month < 1 || month > 12) {
            throw new IllegalArgumentException("month " + month);
        }
        switch (Season.values()[month % 12 / 3]) {
            case WINTER:
                return 0;
            case SPRING:
            case AUTUMN:
                return 12;
            case SUMMER:
                return 25;
            default:
                throw new AssertionError("unreachable");
        }
    }
}
