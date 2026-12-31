package org.red5.io;

import java.util.ArrayList;
import java.util.List;

/**
 * Bean with the property shapes that commons-beanutils addresses with expressions: mapped "entry(key)", indexed "item[0]" and nested
 * "child.name". Every access made through such an expression is recorded.
 */
public class PropertyExpressionBean {

    public static final List<String> CALLS = new ArrayList<>();

    private String name;

    private Child child = new Child();

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public void setEntry(String key, String value) {
        CALLS.add("setEntry");
    }

    public String getItem(int index) {
        CALLS.add("getItem");
        return null;
    }

    public void setItem(int index, String value) {
        CALLS.add("setItem");
    }

    public Child getChild() {
        CALLS.add("getChild");
        return child;
    }

    public static class Child {

        private String name;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            CALLS.add("setChildName");
            this.name = name;
        }
    }

}
