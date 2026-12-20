package com.bharat.streamly.service;

import com.bharat.streamly.document.UserDocument;
import com.bharat.streamly.dto.FollowResponse;
import com.bharat.streamly.dto.ProfileResponse;
import com.bharat.streamly.dto.UserPageResponse;
import com.bharat.streamly.dto.UserSummaryResponse;
import com.bharat.streamly.entity.Follow;
import com.bharat.streamly.entity.PostType;
import com.bharat.streamly.entity.User;
import com.bharat.streamly.exception.InvalidFollowException;
import com.bharat.streamly.exception.UserNotFoundException;
import com.bharat.streamly.repository.FollowRepository;
import com.bharat.streamly.repository.PostRepository;
import com.bharat.streamly.repository.UserRepository;
import com.bharat.streamly.repository.UserSearchRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    private static final Long ME = 1L;

    @Mock private UserRepository userRepository;
    @Mock private FollowRepository followRepository;
    @Mock private PostRepository postRepository;
    @Mock private UserSearchRepository userSearchRepository;

    @InjectMocks
    private UserService userService;

    private final User me = user(ME, "bharat");
    private final User friend = user(2L, "friend");

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(ME, null, List.of()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static User user(Long id, String username) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        return user;
    }

    @Test
    void follow_yourself_isRejected() {
        when(userRepository.findByUsername("bharat")).thenReturn(Optional.of(me));

        assertThatThrownBy(() -> userService.follow("bharat"))
                .isInstanceOf(InvalidFollowException.class);
        verify(followRepository, never()).save(any());
    }

    @Test
    void follow_someone_savesFollow_andReturnsTheirFollowerCount() {
        when(userRepository.findByUsername("friend")).thenReturn(Optional.of(friend));
        when(userRepository.findById(ME)).thenReturn(Optional.of(me));
        when(followRepository.countByFolloweeId(2L)).thenReturn(7L);

        FollowResponse response = userService.follow("friend");

        ArgumentCaptor<Follow> saved = ArgumentCaptor.forClass(Follow.class);
        verify(followRepository).save(saved.capture());
        assertThat(saved.getValue().getFollower()).isSameAs(me);
        assertThat(saved.getValue().getFollowee()).isSameAs(friend);
        assertThat(response.followerCount()).isEqualTo(7L);
        assertThat(response.followedByMe()).isTrue();
    }

    @Test
    void follow_twice_isIdempotent_thanksToUniqueConstraint() {
        when(userRepository.findByUsername("friend")).thenReturn(Optional.of(friend));
        when(userRepository.findById(ME)).thenReturn(Optional.of(me));
        when(followRepository.save(any(Follow.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate (follower_id, followee_id)"));
        when(followRepository.countByFolloweeId(2L)).thenReturn(1L);

        FollowResponse response = userService.follow("friend");

        assertThat(response.followerCount()).isEqualTo(1L);
        assertThat(response.followedByMe()).isTrue();
    }

    @Test
    void follow_unknownUser_throwsNotFound() {
        when(userRepository.findByUsername("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userService.follow("ghost")).isInstanceOf(UserNotFoundException.class);
    }

    @Test
    void unfollow_whenNotFollowing_deletesNothing() {
        when(userRepository.findByUsername("friend")).thenReturn(Optional.of(friend));
        when(followRepository.findByFollowerIdAndFolloweeId(ME, 2L)).thenReturn(Optional.empty());

        FollowResponse response = userService.unfollow("friend");

        assertThat(response.followedByMe()).isFalse();
        verify(followRepository, never()).delete(any());
    }

    @Test
    void profile_countsPostsWithoutStories_andFollowState() {
        when(userRepository.findByUsername("friend")).thenReturn(Optional.of(friend));
        when(postRepository.countByUserIdAndTypeNot(2L, PostType.STORY)).thenReturn(12L);
        when(followRepository.countByFolloweeId(2L)).thenReturn(40L);
        when(followRepository.countByFollowerId(2L)).thenReturn(25L);
        when(followRepository.existsByFollowerIdAndFolloweeId(ME, 2L)).thenReturn(true);

        ProfileResponse profile = userService.profile("friend");

        assertThat(profile).isEqualTo(new ProfileResponse(2L, "friend", 12L, 40L, 25L, true));
    }

    @Test
    void followers_capsPageSizeAt50() {
        when(userRepository.findByUsername("friend")).thenReturn(Optional.of(friend));
        when(followRepository.findByFolloweeId(eq(2L), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        userService.followers("friend", 0, 1000);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(followRepository).findByFolloweeId(eq(2L), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(50);
    }

    @Test
    void search_mapsElasticsearchHitsToUserSummaries() {
        when(userSearchRepository.search(eq("frend"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(new UserDocument(2L, "friend"))));

        UserPageResponse page = userService.search("frend", 0, 20);

        assertThat(page.users()).containsExactly(new UserSummaryResponse(2L, "friend"));
    }
}
