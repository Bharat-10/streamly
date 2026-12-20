package com.bharat.streamly.service;

import com.bharat.streamly.document.PostDocument;
import com.bharat.streamly.dto.LikeResponse;
import com.bharat.streamly.dto.PostPageResponse;
import com.bharat.streamly.dto.PostResponse;
import com.bharat.streamly.dto.StoryGroupResponse;
import com.bharat.streamly.entity.Follow;
import com.bharat.streamly.entity.Post;
import com.bharat.streamly.entity.PostLike;
import com.bharat.streamly.entity.PostType;
import com.bharat.streamly.entity.User;
import com.bharat.streamly.exception.InvalidUploadException;
import com.bharat.streamly.exception.PostNotFoundException;
import com.bharat.streamly.repository.CommentRepository;
import com.bharat.streamly.repository.FollowRepository;
import com.bharat.streamly.repository.PostLikeRepository;
import com.bharat.streamly.repository.PostRepository;
import com.bharat.streamly.repository.PostSearchRepository;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PostServiceTest {

    private static final Long ME = 1L;

    @Mock private UserService userService;
    @Mock private S3Service s3Service;
    @Mock private PostRepository postRepository;
    @Mock private PostLikeRepository postLikeRepository;
    @Mock private CommentRepository commentRepository;
    @Mock private FollowRepository followRepository;
    @Mock private PostSearchRepository postSearchRepository;

    @InjectMocks
    private PostService postService;

    private final User me = user(ME, "bharat");

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(ME, null, List.of()));
        lenient().when(s3Service.getPresignedUrl(anyString()))
                .thenAnswer(inv -> "https://signed.example/" + inv.getArgument(0));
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

    private static Post post(Long id, User owner, PostType type) {
        Post post = new Post();
        post.setId(id);
        post.setUser(owner);
        post.setType(type);
        post.setTitle("title " + id);
        post.setMediaKey("posts/" + id + ".jpg");
        return post;
    }

    private static Follow follow(User follower, User followee) {
        Follow follow = new Follow();
        follow.setFollower(follower);
        follow.setFollowee(followee);
        return follow;
    }

    private static MultipartFile file() {
        MultipartFile file = mock(MultipartFile.class);
        lenient().when(file.isEmpty()).thenReturn(false);
        return file;
    }

    // ---------- create ----------

    @Test
    void create_withoutMedia_isRejected_beforeAnyUpload() {
        assertThatThrownBy(() -> postService.create(PostType.IMAGE, "t", "d", null, null))
                .isInstanceOf(InvalidUploadException.class)
                .hasMessageContaining("Media file is required");
        verifyNoInteractions(s3Service, postRepository);
    }

    @Test
    void create_reelWithoutThumbnail_isRejected() {
        assertThatThrownBy(() -> postService.create(PostType.REEL, "t", "d", file(), null))
                .isInstanceOf(InvalidUploadException.class)
                .hasMessageContaining("Thumbnail is required");
        verifyNoInteractions(s3Service, postRepository);
    }

    @Test
    void create_image_uploadsMedia_savesPost_andIndexesItForSearch() {
        MultipartFile media = file();
        when(userService.currentUser()).thenReturn(me);
        when(s3Service.upload(media, "posts")).thenReturn("posts/abc.jpg");
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setId(10L);
            return p;
        });

        PostResponse response = postService.create(PostType.IMAGE, "Sunset", "Goa", media, null);

        assertThat(response.id()).isEqualTo(10L);
        assertThat(response.mediaUrl()).isEqualTo("https://signed.example/posts/abc.jpg");
        assertThat(response.thumbnailUrl()).isNull();
        assertThat(response.uploaderUsername()).isEqualTo("bharat");
        verify(s3Service, never()).upload(any(), eq("thumbnails"));
        verify(postSearchRepository).save(any(PostDocument.class));
    }

    @Test
    void create_reel_alsoUploadsThumbnail() {
        MultipartFile media = file();
        MultipartFile thumb = file();
        when(userService.currentUser()).thenReturn(me);
        when(s3Service.upload(media, "posts")).thenReturn("posts/reel.mp4");
        when(s3Service.upload(thumb, "thumbnails")).thenReturn("thumbnails/reel.jpg");
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> inv.getArgument(0));

        PostResponse response = postService.create(PostType.REEL, "Reel", null, media, thumb);

        assertThat(response.thumbnailUrl()).isEqualTo("https://signed.example/thumbnails/reel.jpg");
    }

    @Test
    void create_story_expiresIn24Hours_andIsNotSearchable() {
        MultipartFile media = file();
        when(userService.currentUser()).thenReturn(me);
        when(s3Service.upload(media, "posts")).thenReturn("posts/story.jpg");
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> inv.getArgument(0));

        postService.create(PostType.STORY, null, null, media, null);

        ArgumentCaptor<Post> saved = ArgumentCaptor.forClass(Post.class);
        verify(postRepository).save(saved.capture());
        assertThat(saved.getValue().getExpiresAt())
                .isAfter(LocalDateTime.now().plusHours(23).plusMinutes(59))
                .isBefore(LocalDateTime.now().plusHours(24).plusMinutes(1));
        verify(postSearchRepository, never()).save(any(PostDocument.class));
    }

    // ---------- feed ----------

    @Test
    void feed_followingNobody_returnsEmptyPage_withoutQueryingPosts() {
        when(followRepository.findByFollowerId(ME)).thenReturn(List.of());

        PostPageResponse page = postService.feed(0, 10);

        assertThat(page.posts()).isEmpty();
        assertThat(page.hasNext()).isFalse();
        verifyNoInteractions(postRepository);
    }

    @Test
    void feed_capsPageSizeAt50_newestFirst_andExcludesStories() {
        User friend = user(2L, "friend");
        when(followRepository.findByFollowerId(ME)).thenReturn(List.of(follow(me, friend)));
        when(postRepository.findByUserIdInAndTypeNot(eq(List.of(2L)), eq(PostType.STORY), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(post(5L, friend, PostType.IMAGE))));

        PostPageResponse page = postService.feed(0, 500);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(postRepository).findByUserIdInAndTypeNot(eq(List.of(2L)), eq(PostType.STORY), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(50);
        assertThat(pageable.getValue().getSort().getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.DESC);
        assertThat(page.posts()).extracting(PostResponse::id).containsExactly(5L);
    }

    @Test
    void feed_buildsWholePage_withBatchQueries_notOneQueryPerPost() {
        User friend = user(2L, "friend");
        when(followRepository.findByFollowerId(ME)).thenReturn(List.of(follow(me, friend)));
        when(postRepository.findByUserIdInAndTypeNot(eq(List.of(2L)), eq(PostType.STORY), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(post(5L, friend, PostType.IMAGE), post(6L, friend, PostType.REEL))));
        when(postLikeRepository.countByPostIds(List.of(5L, 6L)))
                .thenReturn(List.of(new Object[]{5L, 3L}, new Object[]{6L, 1L}));
        when(commentRepository.countByPostIds(List.of(5L, 6L)))
                .thenReturn(List.<Object[]>of(new Object[]{5L, 2L}));
        when(postLikeRepository.findLikedPostIds(ME, List.of(5L, 6L))).thenReturn(List.of(6L));

        PostPageResponse page = postService.feed(0, 20);

        PostResponse first = page.posts().get(0);
        PostResponse second = page.posts().get(1);
        assertThat(first.likeCount()).isEqualTo(3L);
        assertThat(first.commentCount()).isEqualTo(2L);
        assertThat(first.likedByMe()).isFalse();
        assertThat(second.likeCount()).isEqualTo(1L);
        assertThat(second.commentCount()).isZero();
        assertThat(second.likedByMe()).isTrue();
        // N+1 regression guard: the per-post queries must not be used for a page
        verify(postLikeRepository, never()).countByPostId(any());
        verify(postLikeRepository, never()).existsByUserIdAndPostId(any(), any());
        verify(commentRepository, never()).countByPostId(any());
    }

    // ---------- likes ----------

    @Test
    void like_twice_isIdempotent_thanksToUniqueConstraint() {
        Post p = post(5L, user(2L, "friend"), PostType.IMAGE);
        when(postRepository.findById(5L)).thenReturn(Optional.of(p));
        when(userService.currentUser()).thenReturn(me);
        when(postLikeRepository.save(any(PostLike.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate (user_id, post_id)"));
        when(postLikeRepository.countByPostId(5L)).thenReturn(1L);

        LikeResponse response = postService.like(5L);

        assertThat(response.likeCount()).isEqualTo(1L);
        assertThat(response.likedByMe()).isTrue();
    }

    @Test
    void like_missingPost_throwsNotFound() {
        when(postRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> postService.like(99L)).isInstanceOf(PostNotFoundException.class);
        verify(postLikeRepository, never()).save(any());
    }

    @Test
    void unlike_whenNotLiked_deletesNothing() {
        when(postLikeRepository.findByUserIdAndPostId(ME, 5L)).thenReturn(Optional.empty());
        when(postLikeRepository.countByPostId(5L)).thenReturn(3L);

        LikeResponse response = postService.unlike(5L);

        assertThat(response.likeCount()).isEqualTo(3L);
        assertThat(response.likedByMe()).isFalse();
        verify(postLikeRepository, never()).delete(any());
    }

    // ---------- stories ----------

    @Test
    void stories_includeMyOwn_andAreGroupedPerUserInOrder() {
        User friend = user(2L, "friend");
        when(followRepository.findByFollowerId(ME)).thenReturn(List.of(follow(me, friend)));
        when(postRepository.findByUserIdInAndTypeAndExpiresAtAfter(anyList(), eq(PostType.STORY), any(), any()))
                .thenReturn(List.of(
                        post(31L, friend, PostType.STORY),
                        post(30L, me, PostType.STORY),
                        post(29L, friend, PostType.STORY)));

        List<StoryGroupResponse> groups = postService.stories();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Long>> ids = ArgumentCaptor.forClass(List.class);
        verify(postRepository).findByUserIdInAndTypeAndExpiresAtAfter(ids.capture(), eq(PostType.STORY), any(), any());
        assertThat(ids.getValue()).containsExactlyInAnyOrder(2L, ME);
        assertThat(groups).extracting(StoryGroupResponse::username).containsExactly("friend", "bharat");
        assertThat(groups.get(0).stories()).hasSize(2);
        assertThat(groups.get(1).stories()).hasSize(1);
    }

    // ---------- search ----------

    @Test
    void search_keepsElasticsearchRelevanceOrder_notDatabaseOrder() {
        User friend = user(2L, "friend");
        when(postSearchRepository.search(eq("java"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(
                        new PostDocument(3L, "Java tips", null),
                        new PostDocument(1L, "Learning java", null)), PageRequest.of(0, 10), 2));
        when(postRepository.findByIdIn(List.of(3L, 1L)))
                .thenReturn(List.of(post(1L, friend, PostType.IMAGE), post(3L, friend, PostType.IMAGE)));

        PostPageResponse page = postService.search("java", 0, 10);

        assertThat(page.posts()).extracting(PostResponse::id).containsExactly(3L, 1L);
    }
}
