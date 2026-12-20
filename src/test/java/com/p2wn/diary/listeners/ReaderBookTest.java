package com.p2wn.diary.listeners;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReaderBookTest {
    @Test void everyOccurrenceIsPrivateToItsReader() {
        var page = Component.text("Hi {reader}", NamedTextColor.GOLD)
                .append(Component.text(", {reader}! {Reader} %player_name%"));
        for (String name : new String[]{"ReaderOne", "ReaderTwo", ".Bedrock_User"}) {
            var view = ReaderBookListener.render(page, name);
            assertEquals("Hi " + name + ", " + name + "! {Reader} %player_name%", plain(view));
            assertEquals(NamedTextColor.GOLD, view.color());
        }
        assertEquals("Hi {reader}, {reader}! {Reader} %player_name%", plain(page));
    }

    @Test void ordinaryTextIsUntouched() {
        var page = Component.text("Keep {author}, {{name}} and %vault_prefix%.");
        assertSame(page, ReaderBookListener.render(page, "Sam"));
    }

    private static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }
}
