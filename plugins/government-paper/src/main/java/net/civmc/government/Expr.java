package net.civmc.government;

import java.util.Map;
import java.util.Set;

/**
 * Tiny arithmetic for constitutional settings, so a rule can scale with the nation instead of being a fixed number:
 * "max(3, citizens / 4)", "60 - legislators * 2", "min(12, citizens / 3)". Supports + - * / %, parentheses,
 * min(a,b), max(a,b), round(x), floor(x), ceil(x), numbers and the variables in {@link #VARIABLES}.
 */
final class Expr {

    static final Set<String> VARIABLES = Set.of("citizens", "legislators", "officials", "cash", "debt", "plots", "businesses", "prisoners", "wars", "days", "active_citizens", "active_visitors");

    private final String text;
    private final Map<String, Double> vars;
    private int pos;

    private Expr(String text, Map<String, Double> vars) {
        this.text = text.replace(" ", "").toLowerCase();
        this.vars = vars;
    }

    /** Evaluates, or throws IllegalArgumentException with a readable reason. */
    static double eval(String text, Map<String, Double> vars) {
        Expr e = new Expr(text, vars);
        double v = e.sum();
        if (e.pos != e.text.length()) {
            throw new IllegalArgumentException("unexpected '" + e.text.charAt(e.pos) + "'");
        }
        return v;
    }

    /** Checks a formula is valid, using 1 for every variable. Returns an error or null. */
    static String validate(String text) {
        if (text.length() > 120) {
            return "Formulas are at most 120 characters.";
        }
        Map<String, Double> ones = new java.util.HashMap<>();
        VARIABLES.forEach(v -> ones.put(v, 1.0));
        try {
            eval(text, ones);
            return null;
        } catch (IllegalArgumentException | ArithmeticException e) {
            return "Bad formula (" + e.getMessage() + "). Use numbers, + - * / %, min(), max(), round(), and: " + String.join(", ", VARIABLES);
        }
    }

    private double sum() {
        double v = product();
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c == '+') {
                pos++;
                v += product();
            } else if (c == '-') {
                pos++;
                v -= product();
            } else {
                break;
            }
        }
        return v;
    }

    private double product() {
        double v = unary();
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c == '*') {
                pos++;
                v *= unary();
            } else if (c == '/') {
                pos++;
                double d = unary();
                v = d == 0 ? 0 : v / d;
            } else if (c == '%') {
                pos++;
                double d = unary();
                v = d == 0 ? 0 : v % d;
            } else {
                break;
            }
        }
        return v;
    }

    private double unary() {
        if (pos < text.length() && text.charAt(pos) == '-') {
            pos++;
            return -unary();
        }
        return atom();
    }

    private double atom() {
        if (pos >= text.length()) {
            throw new IllegalArgumentException("formula ends too early");
        }
        char c = text.charAt(pos);
        if (c == '(') {
            pos++;
            double v = sum();
            expect(')');
            return v;
        }
        if (Character.isDigit(c) || c == '.') {
            int start = pos;
            while (pos < text.length() && (Character.isDigit(text.charAt(pos)) || text.charAt(pos) == '.')) {
                pos++;
            }
            return Double.parseDouble(text.substring(start, pos));
        }
        if (Character.isLetter(c)) {
            int start = pos;
            while (pos < text.length() && (Character.isLetterOrDigit(text.charAt(pos)) || text.charAt(pos) == '_')) {
                pos++;
            }
            String word = text.substring(start, pos);
            if (pos < text.length() && text.charAt(pos) == '(') {
                pos++;
                double a = sum();
                double b = Double.NaN;
                if (pos < text.length() && text.charAt(pos) == ',') {
                    pos++;
                    b = sum();
                }
                expect(')');
                return switch (word) {
                    case "min" -> Math.min(a, req(b, word));
                    case "max" -> Math.max(a, req(b, word));
                    case "round" -> Math.round(a);
                    case "floor" -> Math.floor(a);
                    case "ceil" -> Math.ceil(a);
                    default -> throw new IllegalArgumentException("unknown function " + word);
                };
            }
            Double v = vars.get(word);
            if (v == null) {
                throw new IllegalArgumentException("unknown variable " + word);
            }
            return v;
        }
        throw new IllegalArgumentException("unexpected '" + c + "'");
    }

    private static double req(double b, String fn) {
        if (Double.isNaN(b)) {
            throw new IllegalArgumentException(fn + " needs two values");
        }
        return b;
    }

    private void expect(char c) {
        if (pos >= text.length() || text.charAt(pos) != c) {
            throw new IllegalArgumentException("missing '" + c + "'");
        }
        pos++;
    }
}
