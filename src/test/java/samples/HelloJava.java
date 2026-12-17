package samples;

import java.util.function.Function;

public class HelloJava {

    static class Counter {
        private int count;

        int next() {
            return ++count;
        }
    }

    public static String greet(String name) {
        Counter counter = new Counter();
        Function<String, String> greet = n -> "Hello " + n + " #" + counter.next();
        return greet.apply(name);
    }
}
