package xyz.etworks.rbiscript.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One piece of a view's body: Text, Button, VStack, HStack, Spacer, Divider... */
public final class UINode {
    public final String kind;
    public final Object content;
    public final Map<String, Object> props = new LinkedHashMap<>();
    public final List<UINode> children = new ArrayList<>();
    public RCallable action;

    public UINode(String kind, Object content) {
        this.kind = kind;
        this.content = content;
    }

    @Override
    public String toString() {
        return "<" + kind + (content == null ? "" : " " + Values.str(content)) + ">";
    }
}
