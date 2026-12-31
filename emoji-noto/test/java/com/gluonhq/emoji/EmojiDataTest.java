package com.gluonhq.emoji;

import com.gluonhq.emoji.util.EmojiImageUtils;
import com.gluonhq.emoji.util.TextUtils;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.scene.image.ImageView;
import javafx.scene.text.Text;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class EmojiDataTest {
    @BeforeAll
    static void startToolkit() {
        Platform.startup(() -> {});
    }

    @AfterAll
    static void stopToolkit() {
        Platform.exit();
    }

    @Test
    void csvMetadataSurvivesRoundTripThroughThePublicModel() {
        Emoji emoji = Emoji.parseEmojiFromCSVList(List.of(
                "face", "1F600", "1F601", "d", "a", "s", "g", "face.png", "2", "3",
                "face", "face!smile", ":D", ":D!:-D", "Smileys & Emotion", "face-smiling",
                "42", "1.0", "true", "false", "true", "false", "", "older", "newer"));
        Emoji copy = EmojiData.copyEmoji(emoji);
        copy.setNonQualified(emoji.getNonQualified());
        copy.setDocomo(emoji.getDocomo());
        copy.setAu(emoji.getAu());
        copy.setSoftbank(emoji.getSoftbank());
        copy.setGoogle(emoji.getGoogle());
        copy.setImage(emoji.getImage());
        copy.setText(emoji.getText());
        copy.setTextList(emoji.getTextList());
        copy.setSubcategory(emoji.getSubcategory());
        copy.setAddedIn(emoji.getAddedIn());
        copy.setHasImgApple(emoji.hasImgApple());
        copy.setHasImgGoogle(emoji.hasImgGoogle());
        copy.setHasImgTwitter(emoji.hasImgTwitter());
        copy.setHasImgFacebook(emoji.hasImgFacebook());
        copy.setObsoletes(emoji.getObsoletes());
        copy.setObsoletedBy(emoji.getObsoletedBy());
        assertEquals(emoji, copy);
        assertEquals(emoji.hashCode(), copy.hashCode());
        assertEquals(emoji, emoji);
        assertNotEquals(emoji, null);
        assertNotEquals(emoji, "face");
        assertEquals(":face:", emoji.getCodeName());
        assertEquals(List.of("face", "smile"), emoji.getShortNameList());
        assertEquals(List.of(":D", ":-D"), emoji.getTextList());
        assertEquals("😀", emoji.character());
        assertFalse(emoji.isDoubleByte(emoji));
        assertTrue(emoji.toString().contains("1F600"));
        copy.setUnified("2764-FE0F");
        assertNotEquals(emoji, copy);
        assertTrue(copy.isDoubleByte(copy));
        assertEquals("❤️", copy.character());
        assertSame(copy, EmojiData.emojiWithoutTone(copy));
        assertEquals(new Rectangle2D(132, 198, 66, 66), EmojiImageUtils.getViewportFor64(emoji));
        assertEquals(new Rectangle2D(68, 102, 34, 34), EmojiImageUtils.getViewportFor32(emoji));
        assertEquals(new Rectangle2D(44, 66, 22, 22), EmojiImageUtils.getViewportFor20(emoji));
    }

    @Test
    void lookupSupportsAliasesCategoriesAndQualifiedCodepoints() {
        Emoji wave = EmojiData.emojiFromShortName("wave").orElseThrow();
        assertSame(wave, EmojiData.emojiFromCodeName(":wave:").orElseThrow());
        assertTrue(EmojiData.emojiFromCodeName("wave:").isEmpty());
        assertTrue(EmojiData.emojiFromCodeName(":wave").isEmpty());
        assertTrue(EmojiData.emojiFromCodepoints("INVALID").isEmpty());
        assertEquals("👋", EmojiData.emojiForText("wave").orElseThrow());
        assertEquals(wave, EmojiData.emojiFromUnicodeString("👋").orElseThrow());
        assertTrue(EmojiData.emojiFromUnicodeString("abc").isEmpty());
        assertEquals("2764-FE0F", EmojiData.emojiFromCodepoints("2764").orElseThrow().getUnified());
        assertTrue(EmojiData.shortNamesSet().contains("wave"));
        assertTrue(EmojiData.getEmojiCollection().contains(wave));
        assertTrue(EmojiData.categories().contains(wave.getCategory()));
        assertTrue(EmojiData.search("wave heart").contains(wave));
        assertTrue(EmojiData.search("no_such_emoji").isEmpty());
        for (EmojiCategory category : EmojiCategory.values()) {
            List<Emoji> results = EmojiData.emojiFromCategory(category.categoryName());
            assertFalse(results.isEmpty());
            assertTrue(results.stream().allMatch(item -> category.categoryName().contains(item.getCategory())));
            for (int i = 1; i < results.size(); i++) {
                assertTrue(results.get(i - 1).getSortOrder() <= results.get(i).getSortOrder());
            }
            assertFalse(category.getUnicode().isBlank());
            assertTrue(category.getStyleClass().startsWith("emoji-"));
        }
    }

    @Test
    void singleAndPairedTonesRetainTheOriginalWhenUnavailable() {
        Emoji wave = EmojiData.emojiFromShortName("wave").orElseThrow();
        EmojiSkinTone light = EmojiSkinTone.LIGHT_SKIN_TONE;
        EmojiSkinTone dark = EmojiSkinTone.DARK_SKIN_TONE;
        assertNull(EmojiData.emojiWithTone(null, light));
        assertNull(EmojiData.emojiWithoutTone(null));
        assertSame(wave, EmojiData.emojiWithTone(wave, EmojiSkinTone.NO_SKIN_TONE, dark));
        assertSame(wave, EmojiData.emojiWithTone(wave, light, EmojiSkinTone.NO_SKIN_TONE));
        assertSame(wave, EmojiData.emojiWithTone(wave, light, dark));
        assertSame(wave, EmojiData.emojiWithoutTone(EmojiData.emojiWithTone(wave, dark)));
        Emoji pair = EmojiData.emojiFromCodepoints("1F9D1-200D-1F91D-200D-1F9D1").orElseThrow();
        assertEquals("1F9D1-1F3FB-200D-1F91D-200D-1F9D1-1F3FF",
                EmojiData.emojiWithTone(pair, light, dark).getUnified());
        assertEquals("1F9D1-1F3FB-200D-1F91D-200D-1F9D1-1F3FB",
                EmojiData.emojiWithTone(pair, light).getUnified());
        Emoji face = EmojiData.emojiFromCodepoints("1F600").orElseThrow();
        assertSame(face, EmojiData.emojiWithTone(face, light));
        assertSame(EmojiSkinTone.NO_SKIN_TONE, EmojiSkinTone.fromUnicode("unknown"));
    }

    @Test
    void tokenizationPreservesAdjacentEmojiAndUnicodeSequences() {
        assertTrue(TextUtils.convertToStringAndEmojiObjects("").isEmpty());
        assertEquals(List.of("plain text"), TextUtils.convertToStringAndEmojiObjects("plain text"));
        for (String glyph : List.of("😀", "👋🏽", "🇩🇪", "🇫🇷", "👩‍🦰", "👩🏽‍💻", "❤️", "1️⃣", "©️", "🏳️‍🌈")) {
            List<Object> parts = TextUtils.convertToStringAndEmojiObjects("A" + glyph + "B");
            assertEquals(3, parts.size(), glyph);
            assertEquals("A", parts.getFirst());
            assertEquals(glyph, assertInstanceOf(Emoji.class, parts.get(1)).character());
            assertEquals("B", parts.getLast());
        }
        assertEquals(4, TextUtils.convertToStringAndEmojiObjects("😀🇩🇪🇫🇷👋").size());
    }

    @Test
    void viewsUseTheCorrectSpriteAndCacheLargeGlyphs() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Emoji wave = EmojiData.emojiFromShortName("wave").orElseThrow();
            var nodes = TextUtils.convertToTextAndImageNodes("Hi 👋");
            assertEquals("Hi ", assertInstanceOf(Text.class, nodes.getFirst()).getText());
            ImageView small = assertInstanceOf(ImageView.class, nodes.getLast());
            assertEquals(20, small.getFitHeight());
            assertEquals(wave.getUnified(), small.getProperties().get(EmojiImageUtils.IMAGE_VIEW_EMOJI_PROPERTY));
            assertTrue(small.getBaselineOffset() > 0);
            ImageView medium = assertInstanceOf(ImageView.class, TextUtils.convertUnifiedToImageNode("1F44B", 32));
            assertEquals(32, medium.getFitHeight());
            assertSame(EmojiImageUtils.getImage20(), EmojiImageUtils.getImage20());
            assertSame(EmojiImageUtils.getImage32(), EmojiImageUtils.getImage32());
            if (!EmojiImageUtils.isRetina()) {
                assertSame(EmojiImageUtils.getImage20(), small.getImage());
                assertSame(EmojiImageUtils.getImage32(), medium.getImage());
            }
            ImageView large = EmojiImageUtils.emojiView(wave, 64);
            assertEquals(66, large.getImage().getWidth());
            assertSame(large.getImage(), EmojiImageUtils.emojiView(wave, 48).getImage());
            assertNull(assertInstanceOf(ImageView.class, TextUtils.convertUnifiedToImageNode("bad")).getImage());
            for (EmojiSkinTone tone : EmojiSkinTone.values()) {
                assertSame(tone, EmojiSkinTone.fromUnicode(tone.getUnicode()));
                assertFalse(tone.getText().isBlank());
                assertInstanceOf(ImageView.class, tone.getImageView());
            }
            return null;
        });
        Platform.runLater(task);
        task.get(30, TimeUnit.SECONDS);
    }
}
