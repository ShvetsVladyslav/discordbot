package org.baddie.discordbot.members;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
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

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

@RestController
@RequestMapping("/api/event/notifications")
public class EventNotificationsController {
    private static final String MINI_EVENT_CHANNEL = "1576974282179870895";
    private static final String[] MINI_EVENT_IMAGES = {
            "tree.jpg", "star.jpg", "gift.jpg", "bear.jpg", "penguin.jpg", "gingerbread.jpg"
    };
    private static final DateTimeFormatter MINI_EVENT_DATE = DateTimeFormatter.ofPattern("dd.MM.uuuu");
    private static final String MINI_EVENT_BOARD = "https://baddie-new-year-2027.burni.chatgpt.site/events";
    private final JDA jda;
    private final RestClient discord;
    private final String guildId;
    private final String announcementChannel;
    private final String announcementKey;
    private final String notificationKey;

    @Autowired
    public EventNotificationsController(JDA jda, RestClient.Builder builder,
            @Value("${service.discord.token}") String token,
            @Value("${service.discord.guildId:}") String guildId,
            @Value("${service.event.announcement-channel-id:}") String announcementChannel,
            @Value("${service.event.announcement-key:}") String announcementKey,
            @Value("${service.event.notification-key:}") String notificationKey) {
        this(jda, discordClient(builder, token), guildId, announcementChannel, announcementKey, notificationKey);
    }

    EventNotificationsController(JDA jda, RestClient discord, String guildId, String announcementChannel,
                                 String announcementKey, String notificationKey) {
        this.jda = jda;
        this.discord = discord;
        this.guildId = guildId;
        this.announcementChannel = announcementChannel;
        this.announcementKey = announcementKey;
        this.notificationKey = notificationKey;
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

    @PostMapping("/mini-event")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void notifyMiniEvent(@RequestHeader(name = "X-Event-Notification-Key", required = false) String key,
                                @RequestBody MiniEvent event) {
        authorize(notificationKey, key);
        String organizer = event.organizerId();
        String time = miniEventTime(event.start(), event.end());
        if (organizer == null || !organizer.matches("[0-9]{17,20}")
                || event.title() == null || event.title().isBlank() || event.title().length() > 100
                || event.description() == null || event.description().isBlank() || event.description().length() > 2000
                || (event.capacity() != null && event.capacity() < 1) || time == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid mini-event");
        }
        LocalDate date = miniEventDate(event.date());
        if (!(jda.getGuildChannelById(MINI_EVENT_CHANNEL) instanceof GuildMessageChannel channel)
                || !channel.getGuild().getId().equals(guildId) || !channel.canTalk()
                || !channel.getGuild().getSelfMember().hasPermission(channel,
                        Permission.MESSAGE_ATTACH_FILES, Permission.MESSAGE_EMBED_LINKS, Permission.MESSAGE_MENTION_EVERYONE)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Mini-event channel is unavailable");
        }
        sendMiniEvent(channel.getId(), event, organizer, time, date);
    }

    private static String muteMassMentions(String text) {
        return text.replace("@everyone", "@\u200Beveryone").replace("@here", "@\u200Bhere");
    }

    private static LocalDate miniEventDate(String value) {
        if (value == null) return null;
        if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            try {
                LocalDate date = LocalDate.parse(value);
                if (date.getYear() > 0) return date;
            } catch (DateTimeParseException ignored) {
                // Report all malformed dates in the same way.
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid mini-event date");
    }

    private void sendMiniEvent(String channelId, MiniEvent event, String organizer, String time, LocalDate date) {
        String filename = MINI_EVENT_IMAGES[ThreadLocalRandom.current().nextInt(MINI_EVENT_IMAGES.length)];
        var image = new ClassPathResource("event-announcement-images/" + filename);
        String capacity = event.capacity() == null ? "Без ограничений" : event.capacity().toString();
        String schedule = date == null ? time : MINI_EVENT_DATE.format(date) + " · " + time;
        String board = date == null ? MINI_EVENT_BOARD : MINI_EVENT_BOARD + "?day=" + date;
        Map<String, Object> embed = Map.of(
                "title", muteMassMentions(event.title().strip()).replaceAll("\\s+", " "),
                "description", muteMassMentions(event.description().strip()),
                "thumbnail", Map.of("url", "attachment://" + filename),
                "fields", List.of(
                        Map.of("name", "👥 Количество мест", "value", capacity, "inline", true),
                        Map.of("name", date == null ? "🕒 Время" : "🕒 Дата и время", "value", schedule, "inline", true),
                        Map.of("name", "Присоединиться к ивенту:", "value", board)));
        Map<String, Object> payload = Map.of(
                "content", "<@" + organizer + "> организовал ивент\n@here",
                "allowed_mentions", Map.of("parse", List.of("everyone"), "users", List.of(organizer)),
                "attachments", List.of(Map.of("id", 0, "filename", filename)),
                "embeds", List.of(embed));
        var parts = new LinkedMultiValueMap<String, Object>();
        var jsonHeaders = new HttpHeaders();
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
        parts.add("payload_json", new HttpEntity<>(payload, jsonHeaders));
        var imageHeaders = new HttpHeaders();
        imageHeaders.setContentType(MediaType.IMAGE_JPEG);
        parts.add("files[0]", new HttpEntity<>(image, imageHeaders));
        try {
            discord.post().uri("/channels/{id}/messages", channelId)
                    .contentType(MediaType.MULTIPART_FORM_DATA).body(parts).retrieve().toBodilessEntity();
        } catch (RestClientException error) {
            throw discordError(error, false);
        }
    }

    private static String miniEventTime(String start, String end) {
        if (start == null && end == null) return "На протяжении дня";
        String hours = "(?:[01][0-9]|2[0-3]):[0-5][0-9]";
        if (start == null || end == null || !start.matches(hours) || !end.matches(hours)
                || !LocalTime.parse(start).isBefore(LocalTime.parse(end))) return null;
        return start + "–" + end;
    }

    @PostMapping("/santa")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void notifySanta(@RequestHeader(name = "X-Event-Notification-Key", required = false) String key,
                            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
                            @RequestBody DirectMessage notice) {
        authorize(notificationKey, key);
        if (notice.recipientId() == null || !notice.recipientId().matches("[0-9]{17,20}")
                || notice.message() == null || notice.message().isBlank() || notice.message().length() > 2000
                || (idempotencyKey != null && !idempotencyKey.matches("[A-Za-z0-9:-]{1,25}"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid direct message");
        }
        Map<String, Object> body = new HashMap<>(Map.of(
                "content", notice.message(), "allowed_mentions", Map.of("parse", List.of())));
        if (idempotencyKey != null) {
            body.put("nonce", idempotencyKey);
            body.put("enforce_nonce", true);
        }
        try {
            DiscordChannel channel = discord.post().uri("/users/@me/channels")
                    .contentType(MediaType.APPLICATION_JSON).body(Map.of("recipient_id", notice.recipientId()))
                    .retrieve().body(DiscordChannel.class);
            if (channel == null || channel.id() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Discord returned no DM channel");
            }
            send(channel.id(), body, true);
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

    public static void authorize(String expected, String received) {
        if (expected.isBlank() || received == null || !MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), received.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    public record Announcement(String text) {}
    public record DirectMessage(String recipientId, String message) {}
    public record MiniEvent(String organizerId, String title, String description, Long capacity, String start, String end, String date) {}
    private record DiscordChannel(String id) {}
}
