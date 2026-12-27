package io.github.xiaotong6666.meowscope.testtarget;

/** Controlled targets for the official libxposed example's invocation patterns. */
public final class LspApiProbe {
    public static volatile boolean applicationConstructed;

    private LspApiProbe() {}

    public static class Parent {
        public String label;
        public int calls;

        public Parent(String label) {
            this.label = label;
        }

        public String method(String first, Object second) {
            calls++;
            return "base:" + label + ":" + first + ":" + second;
        }
    }

    public static final class Child extends Parent {
        public int childInitialized = 7;

        public Child(String label) {
            super(label);
        }

        @Override
        public String method(String first, Object second) {
            calls++;
            return "child:" + label + ":" + first + ":" + second;
        }
    }

    public static final class Initializer {
        public static String value;

        static {
            value = "initialized";
        }
    }
}
