package samples;

public interface Greeter {

    default String greet() {
        return "Hello";
    }
}
