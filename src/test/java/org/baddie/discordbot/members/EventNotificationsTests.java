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
