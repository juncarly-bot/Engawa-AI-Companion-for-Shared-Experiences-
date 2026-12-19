package dev.engawa.cognitive.graph;

/** A single entity mention extracted from a passage or query. Canonical names are lower-case. */
public final class Mention {
    public String name;
    public String type; // "proper" | "term"
    public double weight;

    public Mention() {}

    public Mention(String name, String type, double weight) {
        this.name = name;
        this.type = type;
        this.weight = weight;
    }

    @Override public String toString() { return name + "(" + type + "," + weight + ")"; }
}
