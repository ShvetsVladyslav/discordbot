package org.baddie.discordbot.members;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.function.LongSupplier;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Autowired;

@Service
public class DiscordMembersService {
    private final RestTemplate restTemplate;
    private final String guildId;
    private final HttpEntity<Void> request;
    private final LongSupplier nanoTime;
    private List<String> cachedUsernames;
    private Map<String, EventProfile> cachedProfiles;
    private List<TierListMember> cachedTierListMembers;
    private List<EventPartner> cachedEventPartners;
    private long cacheLoadedAt;
    private static final long CACHE_TTL_NANOS = Duration.ofMinutes(10).toNanos();

    @Autowired
    public DiscordMembersService(RestTemplateBuilder builder,
                                 @Value("${service.discord.token}") String token,
                                 @Value("${service.discord.guildId:}") String guildId) {
        this(builder.connectTimeout(Duration.ofSeconds(5))
                .readTimeout(Duration.ofSeconds(30)).build(), token, guildId, System::nanoTime);
    }

    DiscordMembersService(RestTemplate restTemplate, String token, String guildId, LongSupplier nanoTime) {
        this.restTemplate = restTemplate;
        this.nanoTime = nanoTime;
        this.guildId = guildId;
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Bot " + token);
        this.request = new HttpEntity<>(headers);
    }

    public List<MemberResponse> getMembers() {
        return loadMembers().stream().map(DiscordMembersService::filter)
                .filter(member -> !member.roles().isEmpty()).toList();
    }

    public synchronized boolean usernameExists(String username) {
        refreshCacheIfNeeded();
        return cachedUsernames.contains(username);
    }

    public synchronized EventProfile getEventProfile(String username) {
        refreshCacheIfNeeded();
        return cachedProfiles.getOrDefault(username, new EventProfile(false, null, List.of(), null, null));
    }

    public synchronized List<TierListMember> getTierListMembers() {
        refreshCacheIfNeeded();
        return cachedTierListMembers;
    }

    public synchronized EventPartner randomEventPartner(String exclude) {
        refreshCacheIfNeeded();
        var eligible = cachedEventPartners.stream().filter(member -> !member.id().equals(exclude)).toList();
        return eligible.isEmpty() ? null : eligible.get(ThreadLocalRandom.current().nextInt(eligible.size()));
    }

    private void refreshCacheIfNeeded() {
        if (cachedUsernames == null || nanoTime.getAsLong() - cacheLoadedAt >= CACHE_TTL_NANOS) {
            List<DiscordMember> members = loadMembers();
            List<String> refreshed = members.stream().map(member -> member.user().username()).toList();
            Map<String, EventProfile> profiles = new HashMap<>();
            List<TierListMember> tierListMembers = new ArrayList<>(members.size());
            for (DiscordMember member : members) {
                String name = displayName(member);
                String avatar = avatarUrl(member);
                profiles.put(member.user().username(), new EventProfile(true, name,
                        member.roles() == null ? List.of() : List.copyOf(member.roles()), member.joined_at(), avatar));
                tierListMembers.add(new TierListMember(member.user().id(), member.user().username(), name, avatar));
            }
            Map<String, EventProfile> refreshedProfiles = Map.copyOf(profiles);
            cachedUsernames = List.copyOf(refreshed);
            cachedProfiles = refreshedProfiles;
            cachedTierListMembers = List.copyOf(tierListMembers);
            cachedEventPartners = members.stream().filter(member -> !Boolean.TRUE.equals(member.user().bot()))
                    .map(member -> new EventPartner(member.user().id(), displayName(member))).toList();
            cacheLoadedAt = nanoTime.getAsLong();
        }
    }

    private List<DiscordMember> loadMembers() {
        if (!guildId.matches("[0-9]{17,20}")) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Configure service.discord.guildId");
        }
        List<DiscordMember> result = new ArrayList<>();
        String after = "0";
        try {
            while (true) {
                DiscordMember[] page = restTemplate.exchange(
                        "https://discord.com/api/v10/guilds/{guildId}/members?limit=1000&after={after}",
                        HttpMethod.GET, request, DiscordMember[].class, guildId, after).getBody();
                if (page == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Empty Discord response");
                }
                for (DiscordMember member : page) {
                    if (member == null || member.user() == null || member.user().username() == null
                            || member.user().id() == null || !member.user().id().matches("[0-9]{17,20}")) {
                        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Discord member response");
                    }
                    result.add(member);
                }
                if (page.length < 1000) {
                    return List.copyOf(result);
                }
                String next = page[page.length - 1].user().id();
                if (new java.math.BigInteger(next).compareTo(new java.math.BigInteger(after)) <= 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Discord pagination did not advance");
                }
                after = next;
            }
        } catch (RestClientException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Failed to load Discord members", error);
        }
    }

    static MemberResponse filter(DiscordMember member) {
        List<String> roles = Arrays.stream(DiscordMemberRole.values())
                .filter(role -> member.roles() != null && member.roles().contains(role.getId()))
                .map(DiscordMemberRole::getDisplayName).toList();
        return new MemberResponse(displayName(member), roles);
    }

    private static String displayName(DiscordMember member) {
        String nick = member.nick();
        if (nick == null || nick.isBlank()) {
            nick = member.user().global_name();
        }
        if (nick == null || nick.isBlank()) {
            nick = member.user().username();
        }
        return nick;
    }

    private String avatarUrl(DiscordMember member) {
        var user = member.user();
        if (isAvatarHash(member.avatar())) {
            return imageUrl("guilds/" + guildId + "/users/" + user.id() + "/avatars/", member.avatar());
        }
        if (isAvatarHash(user.avatar())) {
            return imageUrl("avatars/" + user.id() + "/", user.avatar());
        }
        String discriminator = user.discriminator();
        int index = discriminator != null && discriminator.matches("[0-9]{1,4}")
                && Integer.parseInt(discriminator) > 0
                ? Integer.parseInt(discriminator) % 5
                : new BigInteger(user.id()).shiftRight(22).mod(BigInteger.valueOf(6)).intValue();
        return "https://cdn.discordapp.com/embed/avatars/" + index + ".png?size=512";
    }

    private static boolean isAvatarHash(String hash) {
        return hash != null && hash.matches("(a_)?[a-f0-9]{32}");
    }

    private static String imageUrl(String path, String hash) {
        // Animated WebP also supports avatars originally uploaded in newer image formats.
        return "https://cdn.discordapp.com/" + path + hash
                + (hash.startsWith("a_") ? ".webp?size=512&animated=true" : ".png?size=512");
    }

    public record EventProfile(boolean member, String displayName, List<String> roles, String joined_at,
                               String avatarUrl) {
        public EventProfile(boolean member, String displayName) {
            this(member, displayName, List.of(), null, null);
        }
        public EventProfile(boolean member, String displayName, List<String> roles, String joined_at) {
            this(member, displayName, roles, joined_at, null);
        }
    }
    public record MemberResponse(String nick, List<String> roles) {}
    public record TierListMember(String id, String username, String displayName, String avatarUrl) {}
    public record EventPartner(String id, String displayName) {}
    public record DiscordMember(String nick, List<String> roles, DiscordUser user, String joined_at, String avatar) {
        public DiscordMember(String nick, List<String> roles, DiscordUser user) {
            this(nick, roles, user, null, null);
        }
        public DiscordMember(String nick, List<String> roles, DiscordUser user, String joined_at) {
            this(nick, roles, user, joined_at, null);
        }
    }
    public record DiscordUser(String id, String username, String global_name, String avatar, String discriminator, Boolean bot) {
        public DiscordUser(String id, String username, String global_name, String avatar, String discriminator) {
            this(id, username, global_name, avatar, discriminator, false);
        }
        public DiscordUser(String id, String username, String global_name) {
            this(id, username, global_name, null, "0", false);
        }
    }
}
