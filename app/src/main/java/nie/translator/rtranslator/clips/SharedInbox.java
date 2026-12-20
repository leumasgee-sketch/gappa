package nie.translator.rtranslator.clips;

import java.util.ArrayList;
import java.util.List;

/** mr21: voice clips and texts shared into the app, waiting for the Walkie Talkie screen to pick them up. */
public final class SharedInbox {
    public static class Item {
        public final String audioPath;   // null for text
        public final String mime;
        public final String text;        // null for audio

        Item(String audioPath, String mime, String text) {
            this.audioPath = audioPath;
            this.mime = mime;
            this.text = text;
        }

        public boolean isAudio() {
            return audioPath != null;
        }
    }

    private static final List<Item> items = new ArrayList<>();

    private SharedInbox() {
    }

    public static synchronized void addAudio(String path, String mime) {
        items.add(new Item(path, mime, null));
    }

    public static synchronized void addText(String text) {
        items.add(new Item(null, null, text));
    }

    public static synchronized Item next() {
        return items.isEmpty() ? null : items.remove(0);
    }

    public static synchronized boolean isEmpty() {
        return items.isEmpty();
    }
}
