package org.baddie.discordbot.members;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EventMembershipControllerTests {
    private final DiscordMembersService service = mock(DiscordMembersService.class);
    private final EventMembershipController controller = new EventMembershipController(service, "test-event-key");

    @Test void delegatesExactUsernameAndReturnsBoolean() {
        when(service.usernameExists("operator")).thenReturn(true);
        assertThat(controller.exists("operator")).isTrue();
        assertThat(controller.exists("unknown")).isFalse();
        verify(service).usernameExists("operator");
        verify(service).usernameExists("unknown");
    }

    @Test void rejectsBlankOrOversizedUsername() {
        for (String username : new String[]{"", "   ", "x".repeat(33)}) {
            assertThatThrownBy(() -> controller.exists(username))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                    error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
            assertThatThrownBy(() -> controller.profile(username))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                    error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verifyNoInteractions(service);
    }

    @Test void profileDelegatesExactUsername() {
        var profile = new DiscordMembersService.EventProfile(true, "server nickname");
        when(service.getEventProfile("operator")).thenReturn(profile);
        assertThat(controller.profile("operator")).isEqualTo(profile);
        verify(service).getEventProfile("operator");
    }

    @Test void partnerRequiresTheServerKeyAndUsesTheViewerId() {
        String viewer = "123456789012345679";
        var partner = new DiscordMembersService.EventPartner("123456789012345680", "Снежок");
        assertThatThrownBy(() -> controller.partner(viewer, "invalid"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        verifyNoInteractions(service);
        when(service.randomEventPartner(viewer)).thenReturn(partner);
        assertThat(controller.partner(viewer, "test-event-key")).isEqualTo(partner);
    }

    @Test void fullRosterRequiresTheKeyAndReturnsMemberIdentitiesAndAvatars() throws Exception {
        var avatar = "https://cdn.discordapp.com/embed/avatars/0.png";
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/event/members"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
        verifyNoInteractions(service);

        when(service.getTierListMembers()).thenReturn(java.util.List.of(new DiscordMembersService.TierListMember(
                "123456789012345679", "luckerfourleaf", "это sunny", avatar)));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/event/members")
                        .header("X-Event-Notification-Key", "test-event-key"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", "no-store"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].id").value("123456789012345679"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].username").value("luckerfourleaf"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].displayName").value("это sunny"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$[0].avatarUrl").value(avatar));
    }

    @Test void profileJsonIncludesAvatarUrlAlongsideExistingFields() throws Exception {
        var avatar = "https://cdn.discordapp.com/avatars/123456789012345679/" + "a".repeat(32) + ".png?size=512";
        when(service.getEventProfile("luckerfourleaf")).thenReturn(new DiscordMembersService.EventProfile(
                true, "это sunny", java.util.List.of("998350106023698432"), "2020-06-01T00:00:00Z", avatar));
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/event/members/profile")
                        .param("username", "luckerfourleaf"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.member").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.displayName").value("это sunny"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.roles[0]").value("998350106023698432"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.joined_at").value("2020-06-01T00:00:00Z"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.avatarUrl").value(avatar));
    }
}
