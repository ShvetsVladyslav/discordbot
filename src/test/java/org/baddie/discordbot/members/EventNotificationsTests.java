package org.baddie.discordbot.members;

import com.jayway.jsonpath.JsonPath;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockMakers;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class EventNotificationsTests {
    private static final String GUILD = "111111111111111111";
    private static final String CHANNEL = "222222222222222222";
    private static final String USER = "333333333333333333";
    private static final String API = "https://discord.example";
    private MockRestServiceServer server;
    private EventNotificationsController controller;

    @BeforeEach
    void setUp() {
        var proxy = withSettings().mockMaker(MockMakers.PROXY);
        JDA jda = mock(JDA.class, proxy);
        TextChannel channel = mock(TextChannel.class, proxy);
        Guild guild = mock(Guild.class, proxy);
        Member bot = mock(Member.class, proxy);
        when(jda.getGuildChannelById(CHANNEL)).thenReturn(channel);
        when(jda.getGuildChannelById("1576974282179870895")).thenReturn(channel);
        when(channel.getGuild()).thenReturn(guild);
        when(channel.getId()).thenReturn(CHANNEL);
        when(channel.canTalk()).thenReturn(true);
        when(guild.getId()).thenReturn(GUILD);
        when(guild.getSelfMember()).thenReturn(bot);
        when(bot.hasPermission(channel, Permission.MESSAGE_MENTION_EVERYONE)).thenReturn(true);
        when(bot.hasPermission(channel, Permission.MESSAGE_ATTACH_FILES, Permission.MESSAGE_EMBED_LINKS,
                Permission.MESSAGE_MENTION_EVERYONE)).thenReturn(true);
        var builder = RestClient.builder().baseUrl(API);
        server = MockRestServiceServer.bindTo(builder).build();
        controller = new EventNotificationsController(jda, builder.build(), GUILD, CHANNEL, "announcement-key",
                "dm-key");
    }

    @Test
    void announcementPingsOnlyHereWithItsOwnKey() {
        var announcement = new EventNotificationsController.Announcement("Ивент @everyone @here <@123>");
        assertThatThrownBy(() -> controller.announce("dm-key", announcement))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content").value("@here\nИвент @\u200Beveryone @\u200Bhere <@123>"))
                .andExpect(jsonPath("$.allowed_mentions.parse[0]").value("everyone"))
                .andRespond(withSuccess());
        controller.announce("announcement-key", announcement);
        server.verify();
    }

    @Test
    void announcesMiniEventsWithOneImageAndOnlyTheControlledHereMention() {
        var event = new EventNotificationsController.MiniEvent(USER, "Катка", "Заходим в голосовой @here @everyone", 8L, null, null, "2026-12-12");
        assertThatThrownBy(() -> controller.notifyMiniEvent("announcement-key", event))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages")).andExpect(method(HttpMethod.POST))
                .andExpect(miniEventWithImage("Катка", "Заходим в голосовой @\u200Bhere @\u200Beveryone",
                        "8", "12.12.2026 · На протяжении дня", "2026-12-12"))
                .andRespond(withSuccess());
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages"))
                .andExpect(miniEventWithImage("Фильм", "Смотрим вместе", "Без ограничений", "13.12.2026 · 19:30–21:00", "2026-12-13"))
                .andRespond(withSuccess());
        controller.notifyMiniEvent("dm-key", event);
        controller.notifyMiniEvent("dm-key",
                new EventNotificationsController.MiniEvent(USER, "Фильм", "Смотрим вместе", null, "19:30", "21:00", "2026-12-13"));
        server.verify();
    }

    @Test
    void preservesLongDescriptionsInOneCompactAnnouncement() {
        String title = "Очень длинная игра";
        String description = "я".repeat(1999) + "!";
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages"))
                .andExpect(miniEventWithImage(title, description, "Без ограничений", "На протяжении дня", null))
                .andRespond(withSuccess());
        controller.notifyMiniEvent("dm-key",
                new EventNotificationsController.MiniEvent(USER, title, description, null, null, null, null));
        server.verify();
    }

    @Test
    void rejectsAnImpossibleMiniEventDate() {
        var event = new EventNotificationsController.MiniEvent(USER, "Кино", "Описание", null, null, null,
                "2026-02-29");
        assertThatThrownBy(() -> controller.notifyMiniEvent("dm-key", event))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        server.verify();
    }

    private static RequestMatcher miniEventWithImage(String title, String description, String capacity, String time, String date) {
        return request -> {
            MediaType contentType = request.getHeaders().getContentType();
            assertThat(contentType.isCompatibleWith(MediaType.MULTIPART_FORM_DATA)).isTrue();
            String boundary = contentType.getParameter("boundary");
            byte[] bytes = ((MockClientHttpRequest) request).getBodyAsBytes();
            String[] sections = new String(bytes, StandardCharsets.ISO_8859_1)
                    .split(Pattern.quote("--" + boundary), -1);
            assertThat(sections).hasSize(4);
            assertThat(sections[1]).contains("name=\"payload_json\"");
            int jsonStart = sections[1].indexOf("\r\n\r\n") + 4;
            String json = new String(sections[1].substring(jsonStart).getBytes(StandardCharsets.ISO_8859_1),
                    StandardCharsets.UTF_8);
            var payload = JsonPath.parse(json);
            assertThat(payload.<String>read("$.content")).isEqualTo("<@" + USER + "> организовал ивент\n@here");
            assertThat(payload.<List<String>>read("$.allowed_mentions.parse")).containsExactly("everyone");
            assertThat(payload.<List<String>>read("$.allowed_mentions.users")).containsExactly(USER);
            assertThat(payload.<String>read("$.embeds[0].title")).isEqualTo(title);
            assertThat(payload.<String>read("$.embeds[0].description")).isEqualTo(description);
            assertThat(payload.<String>read("$.embeds[0].fields[0].value")).isEqualTo(capacity);
            assertThat(payload.<String>read("$.embeds[0].fields[1].value")).isEqualTo(time);
            assertThat(payload.<String>read("$.embeds[0].fields[2].name")).isEqualTo("Присоединиться к ивенту:");
            assertThat(payload.<String>read("$.embeds[0].fields[2].value"))
                    .isEqualTo("https://baddie-new-year-2027.burni.chatgpt.site/events" + (date == null ? "" : "?day=" + date));
            String filename = payload.read("$.attachments[0].filename");
            assertThat(payload.<String>read("$.embeds[0].thumbnail.url")).isEqualTo("attachment://" + filename);
            assertThat(filename).isIn("tree.jpg", "star.jpg", "gift.jpg", "bear.jpg", "penguin.jpg", "gingerbread.jpg");
            assertThat(sections[2]).contains("name=\"files[0]\"; filename=\"" + filename + "\"", "image/jpeg");
            int fileStart = sections[2].indexOf("\r\n\r\n") + 4;
            byte[] image = sections[2].substring(fileStart, sections[2].length() - 2)
                    .getBytes(StandardCharsets.ISO_8859_1);
            assertThat(image).isEqualTo(new ClassPathResource("event-announcement-images/" + filename).getContentAsByteArray());
        };
    }

    @Test
    void sendsTheSuppliedMessageWithOnlyTheTwoBodyFields() {
        String text = "Тестовое сообщение\nВторая строка @here";
        server.expect(requestTo(API + "/users/@me/channels")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.recipient_id").value(USER))
                .andRespond(withSuccess("{\"id\":\"" + CHANNEL + "\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages"))
                .andExpect(jsonPath("$.content").value(text))
                .andExpect(jsonPath("$.allowed_mentions.parse").isEmpty())
                .andExpect(jsonPath("$.nonce").doesNotExist())
                .andRespond(withSuccess());
        controller.notifySanta("dm-key", null, new EventNotificationsController.DirectMessage(USER, text));
        server.verify();
    }

    @Test
    void supportsDeduplicationForAutomaticRetries() {
        server.expect(requestTo(API + "/users/@me/channels")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.recipient_id").value(USER))
                .andRespond(withSuccess("{\"id\":\"" + CHANNEL + "\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages"))
                .andExpect(jsonPath("$.content").value("У тебя новое сообщение"))
                .andExpect(jsonPath("$.allowed_mentions.parse").isEmpty())
                .andExpect(jsonPath("$.nonce").value("ny27:d:1"))
                .andExpect(jsonPath("$.enforce_nonce").value(true))
                .andRespond(withSuccess());
        controller.notifySanta("dm-key", "ny27:d:1",
                new EventNotificationsController.DirectMessage(USER, "У тебя новое сообщение"));
        server.verify();
    }

    @Test
    void reportsClosedDirectMessagesWithoutRetryingThem() {
        server.expect(requestTo(API + "/users/@me/channels"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> controller.notifySanta("dm-key", null,
                new EventNotificationsController.DirectMessage(USER, "Тестовое сообщение")))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode().value()).isEqualTo(422));
        server.verify();
    }
}
