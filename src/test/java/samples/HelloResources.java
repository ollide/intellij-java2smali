package samples;

public class HelloResources {
    void show(int id) {
    }

    public void resources() {
        show(android.R.id.content);
        show(R.string.title);
        show(R.layout.main);
        int[] attributes = R.styleable.Hello;
        show(attributes[R.styleable.Hello_size]);
        show(0x7f0f0099);
    }
}
