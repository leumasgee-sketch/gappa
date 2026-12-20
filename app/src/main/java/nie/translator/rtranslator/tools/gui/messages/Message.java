/*
 * RTranslator Marathi (mr15): one line of the conversation, the recognised text (textToTranslate)
 * and its translation (text). Replaces the Bluetooth message class of upstream Conversation mode.
 *
 * Licensed under the Apache License, Version 2.0.
 */

package nie.translator.rtranslator.tools.gui.messages;

import android.os.Parcel;
import android.os.Parcelable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class Message implements Parcelable {
    @Nullable
    private String textToTranslate;
    @NonNull
    private String text;
    @Nullable
    private String annotation;   // mr19: culture layer notes/warnings/options as JSON (see culture.Annotation)

    public Message(@NonNull String text) {
        this.text = text;
    }

    public Message(@Nullable String textToTranslate, @NonNull String text) {
        this.textToTranslate = textToTranslate;
        this.text = text;
    }

    @NonNull
    public String getText() {
        return text;
    }

    public void setText(@NonNull String text) {
        this.text = text;
    }

    @Nullable
    public String getAnnotation() {
        return annotation;
    }

    public void setAnnotation(@Nullable String annotation) {
        this.annotation = annotation;
    }

    @Nullable
    public String getTextToTranslate() {
        return textToTranslate;
    }

    public void setTextToTranslate(@Nullable String textToTranslate) {
        this.textToTranslate = textToTranslate;
    }

    public static final Creator<Message> CREATOR = new Creator<Message>() {
        @Override
        public Message createFromParcel(Parcel in) {
            return new Message(in);
        }

        @Override
        public Message[] newArray(int size) {
            return new Message[size];
        }
    };

    private Message(Parcel in) {
        textToTranslate = in.readString();
        String t = in.readString();
        text = t != null ? t : "";
        annotation = in.readString();
    }

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel parcel, int flags) {
        // mr15: the original text is kept too (upstream dropped it, so it vanished after the screen reconnected)
        parcel.writeString(textToTranslate);
        parcel.writeString(text);
        parcel.writeString(annotation);
    }
}
