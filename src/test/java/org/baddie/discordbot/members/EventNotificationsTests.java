package org.baddie.discordbot.members;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockMakers;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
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
    void announcesMiniEventsWithOnlyTheOrganizerMentioned() {
        var event = new EventNotificationsController.MiniEvent(USER, "Катка", "Заходим в голосовой @here", 8L, null, null);
        assertThatThrownBy(() -> controller.notifyMiniEvent("announcement-key", event))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages")).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.content").value("🎄 **BADDIE | Катка**\n📣 <@" + USER
                        + "> организовал ивент\n\nЗаходим в голосовой @here\n\n"
                        + "👥 **Количество мест:** 8\n🕒 **Время:** На протяжении дня"))
                .andExpect(jsonPath("$.allowed_mentions.parse").isEmpty())
                .andExpect(jsonPath("$.allowed_mentions.users[0]").value(USER))
                .andExpect(jsonPath("$.flags").value(4))
                .andExpect(jsonPath("$.embeds").doesNotExist())
                .andRespond(withSuccess());
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages"))
                .andExpect(jsonPath("$.content").value("🎄 **BADDIE | Фильм**\n📣 <@" + USER
                        + "> организовал ивент\n\nСмотрим вместе\n\n"
                        + "👥 **Количество мест:** Без ограничений\n🕒 **Время:** 19:30–21:00"))
                .andRespond(withSuccess());
        controller.notifyMiniEvent("dm-key", event);
        controller.notifyMiniEvent("dm-key",
                new EventNotificationsController.MiniEvent(USER, "Фильм", "Смотрим вместе", null, "19:30", "21:00"));
        server.verify();
    }

    @Test
    void preservesLongDescriptionsInASecondMessageWithoutAnotherPing() {
        String title = "Очень длинная игра";
        String description = "я".repeat(1999) + "!";
        String header = "🎄 **BADDIE | " + title + "**\n📣 <@" + USER + "> организовал ивент\n\n";
        String details = "\n\n👥 **Количество мест:** Без ограничений\n🕒 **Время:** На протяжении дня";
        int split = 2000 - header.length() - details.length();
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages"))
                .andExpect(jsonPath("$.content").value(header + description.substring(0, split)))
                .andExpect(jsonPath("$.allowed_mentions.users[0]").value(USER))
                .andRespond(withSuccess());
        server.expect(requestTo(API + "/channels/" + CHANNEL + "/messages"))
                .andExpect(jsonPath("$.content").value(description.substring(split) + details))
                .andExpect(jsonPath("$.allowed_mentions.users").isEmpty())
                .andRespond(withSuccess());
        controller.notifyMiniEvent("dm-key",
                new EventNotificationsController.MiniEvent(USER, title, description, null, null, null));
        server.verify();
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
