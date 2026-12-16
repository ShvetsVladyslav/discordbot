package org.baddie.discordbot.members;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/event/members")
public class EventMembershipController {
    private final DiscordMembersService service;
    private final String eventKey;

    public EventMembershipController(DiscordMembersService service,
                                     @Value("${service.event.notification-key:}") String eventKey) {
        this.service = service;
        this.eventKey = eventKey;
    }

    @GetMapping
    @Operation(summary = "List guild members and avatars (shared 10-minute cache)")
    public ResponseEntity<List<DiscordMembersService.TierListMember>> members() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.getTierListMembers());
    }

    @GetMapping("/partner")
    @Operation(summary = "Pick a random human guild member for the event site")
    public DiscordMembersService.EventPartner partner(@RequestParam String exclude,
            @RequestHeader(name = "X-Event-Notification-Key", required = false) String key) {
        EventNotificationsController.authorize(eventKey, key);
        if (!exclude.matches("[0-9]{17,20}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Discord user ID");
        }
        var member = service.randomEventPartner(exclude);
        if (member == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No eligible partner");
        return member;
    }

    @GetMapping("/exists")
    @Operation(summary = "Check guild membership by Discord username (10-minute cache)")
    public boolean exists(@RequestParam String username) {
        validateUsername(username);
        return service.usernameExists(username);
    }

    @GetMapping("/profile")
    @Operation(summary = "Get guild profile and avatar URL by Discord username (shared 10-minute cache)")
    public DiscordMembersService.EventProfile profile(@RequestParam String username) {
        validateUsername(username);
        return service.getEventProfile(username);
    }

    private static void validateUsername(String username) {
        if (username.isBlank() || username.length() > 32) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Discord username");
        }
    }
}
