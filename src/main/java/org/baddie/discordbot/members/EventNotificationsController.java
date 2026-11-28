package org.baddie.discordbot.members;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/event/notifications")
public class EventNotificationsController {
    private final JDA jda;
    private final RestClient discord;
    private final String guildId;
    private final String announcementChannel;
    private final String announcementKey;
    private final String notificationKey;
    private final String siteUrl;

    @Autowired
    public EventNotificationsController(JDA jda, RestClient.Builder builder,
            @Value("${service.discord.token}") String token,
            @Value("${service.discord.guildId:}") String guildId,
            @Value("${service.event.announcement-channel-id:}") String announcementChannel,
            @Value("${service.event.announcement-key:}") String announcementKey,
            @Value("${service.event.notification-key:}") String notificationKey,
            @Value("${service.event.site-url:}") String siteUrl) {
        this(jda, discordClient(builder, token), guildId, announcementChannel, announcementKey, notificationKey, siteUrl);
    }

    EventNotificationsController(JDA jda, RestClient discord, String guildId, String announcementChannel,
                                 String announcementKey, String notificationKey, String siteUrl) {
        this.jda = jda;
        this.discord = discord;
        this.guildId = guildId;
        this.announcementChannel = announcementChannel;
        this.announcementKey = announcementKey;
        this.notificationKey = notificationKey;
        this.siteUrl = siteUrl;
    }

    private static RestClient discordClient(RestClient.Builder builder, String token) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).build());
        factory.setReadTimeout(Duration.ofSeconds(5));
        return builder.clone().requestFactory(factory)
                .baseUrl("https://discord.com/api/v10")
                .defaultHeader("Authorization", "Bot " + token).build();
    }

    @PostMapping("/announcement")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void announce(@RequestHeader(name = "X-Event-Announcement-Key", required = false) String key,
                         @RequestBody Announcement announcement) {
        authorize(announcementKey, key);
        String text = announcement.text() == null ? "" : announcement.text().strip()
                .replace("@everyone", "@\u200Beveryone").replace("@here", "@\u200Bhere");
        if (text.isBlank() || text.length() > 1994) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid announcement text");
        }
        if (announcementChannel.isBlank() || !(jda.getGuildChannelById(announcementChannel) instanceof GuildMessageChannel channel)
                || !channel.getGuild().getId().equals(guildId) || !channel.canTalk()
                || !channel.getGuild().getSelfMember().hasPermission(channel, Permission.MESSAGE_MENTION_EVERYONE)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Announcement channel is unavailable");
        }
        send(channel.getId(), Map.of("content", "@here\n" + text,
                "allowed_mentions", Map.of("parse", List.of("everyone"))), false);
    }

    @PostMapping("/santa")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void notifySanta(@RequestHeader(name = "X-Event-Notification-Key", required = false) String key,
                            @RequestBody SantaNotice notice) {
        authorize(notificationKey, key);
        if (notice.recipientId() == null || !notice.recipientId().matches("[0-9]{17,20}")
                || notice.notificationId() == null || !notice.notificationId().matches("[A-Za-z0-9:-]{1,25}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Santa notification");
        }
        String sender = "santa".equals(notice.from()) ? "Тайного Санты"
                : "recipient".equals(notice.from()) ? "подопечного" : null;
        if (sender == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid sender role");
        }
        URI site = SantaNotificationPoller.siteOrigin(siteUrl);
        try {
            DiscordChannel channel = discord.post().uri("/users/@me/channels")
                    .contentType(MediaType.APPLICATION_JSON).body(Map.of("recipient_id", notice.recipientId()))
                    .retrieve().body(DiscordChannel.class);
            if (channel == null || channel.id() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Discord returned no DM channel");
            }
            send(channel.id(), Map.of(
                    "content", "У тебя новое сообщение от " + sender + ". Посмотри на сайте: "
                            + site.resolve("/secret-santa"),
                    "allowed_mentions", Map.of("parse", List.of()),
                    "nonce", notice.notificationId(), "enforce_nonce", true), true);
        } catch (RestClientException error) {
            throw discordError(error, true);
        }
    }

    private void send(String channelId, Map<String, Object> body, boolean directMessage) {
        try {
            discord.post().uri("/channels/{id}/messages", channelId)
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
        } catch (RestClientException error) {
            throw discordError(error, directMessage);
        }
    }

    private static ResponseStatusException discordError(RestClientException error, boolean directMessage) {
        if (directMessage && error instanceof RestClientResponseException failure
                && (failure.getStatusCode().value() == 403 || failure.getStatusCode().value() == 404)) {
            return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Discord DM is unavailable");
        }
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Discord notification failed");
    }

    private static void authorize(String expected, String received) {
        if (expected.isBlank() || received == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), received.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    public record Announcement(String text) {}
    public record SantaNotice(String recipientId, String from, String notificationId) {}
    private record DiscordChannel(String id) {}
}
