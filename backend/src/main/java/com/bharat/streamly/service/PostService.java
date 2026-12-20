package com.bharat.streamly.service;

import com.bharat.streamly.document.PostDocument;
import com.bharat.streamly.dto.*;
import com.bharat.streamly.entity.*;
import com.bharat.streamly.exception.InvalidUploadException;
import com.bharat.streamly.exception.PostNotFoundException;
import com.bharat.streamly.repository.*;
import com.bharat.streamly.util.SecurityUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class PostService {

    private final UserService userService;
    private final S3Service s3Service;
    private final PostRepository postRepository;
    private final PostLikeRepository postLikeRepository;
    private final CommentRepository commentRepository;
    private final FollowRepository followRepository;
    private final PostSearchRepository postSearchRepository;

    public PostResponse create(PostType type,
                               String title,
                               String description,
                               MultipartFile media,
                               MultipartFile thumbnail) {

        if (media == null || media.isEmpty()) {
            throw new InvalidUploadException("Media file is required");
        }
        if ((type == PostType.VIDEO || type == PostType.REEL)
                && (thumbnail == null || thumbnail.isEmpty())) {
            throw new InvalidUploadException("Thumbnail is required for video and reel");
        }
        Post post = new Post();
        post.setUser(userService.currentUser());
        post.setType(type);
        post.setTitle(title);
        post.setDescription(description);
        post.setMediaKey(s3Service.upload(media, "posts"));
        if (type == PostType.VIDEO || type == PostType.REEL) {
            post.setThumbnailKey(s3Service.upload(thumbnail, "thumbnails"));
        }
        if (type == PostType.STORY) {
            post.setExpiresAt(LocalDateTime.now().plusHours(24));
        }
        Post saved = postRepository.save(post);
        if (type != PostType.STORY) {
            postSearchRepository.save(new PostDocument(saved.getId(), saved.getTitle(), saved.getDescription()));
        }
        return toPostResponse(saved);

    }

    // Single post (create / getById): 3 small queries are fine here.
    private PostResponse toPostResponse(Post post) {
        return toPostResponse(post,
                postLikeRepository.countByPostId(post.getId()),
                postLikeRepository.existsByUserIdAndPostId(SecurityUtils.currentUserId(), post.getId()),
                commentRepository.countByPostId(post.getId()));
    }

    private PostResponse toPostResponse(Post post, long likeCount, boolean likedByMe, long commentCount) {
        return new PostResponse(
                post.getId(),
                post.getType(),
                post.getTitle(),
                post.getDescription(),
                s3Service.getPresignedUrl(post.getMediaKey()),
                post.getThumbnailKey() != null ? s3Service.getPresignedUrl(post.getThumbnailKey()) : null,
                post.getUser().getId(),
                post.getUser().getUsername(),
                post.getCreatedAt(),
                likeCount,
                likedByMe,
                commentCount
        );
    }

    // A whole page of posts: 3 batch queries in total instead of 3 per post (fixes the N+1 problem).
    private List<PostResponse> toPostResponses(List<Post> posts) {
        if (posts.isEmpty()) {
            return List.of();
        }
        List<Long> ids = posts.stream().map(Post::getId).toList();
        Map<Long, Long> likeCounts = toCountMap(postLikeRepository.countByPostIds(ids));
        Map<Long, Long> commentCounts = toCountMap(commentRepository.countByPostIds(ids));
        Set<Long> likedByMe = new HashSet<>(postLikeRepository.findLikedPostIds(SecurityUtils.currentUserId(), ids));
        return posts.stream()
                .map(post -> toPostResponse(post,
                        likeCounts.getOrDefault(post.getId(), 0L),
                        likedByMe.contains(post.getId()),
                        commentCounts.getOrDefault(post.getId(), 0L)))
                .toList();
    }

    private static Map<Long, Long> toCountMap(List<Object[]> rows) {
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : rows) {
            counts.put((Long) row[0], (Long) row[1]);
        }
        return counts;
    }

    public PostResponse getById(Long id) {
        Post post = postRepository.findById(id).orElseThrow(() -> new PostNotFoundException("Post not found"));
        return toPostResponse(post);
    }

    public PostPageResponse feed(int page, int size) {
        List<Follow> follows = followRepository.findByFollowerId(SecurityUtils.currentUserId());
        if (follows.isEmpty()) {
            return new PostPageResponse(List.of(), page, false);
        }
        List<Long> userIds = follows.stream().map(x -> x.getFollowee().getId()).toList();
        Pageable pageable = PageRequest.of(page, Math.min(size, 50), Sort.by("createdAt").descending());
        Slice<Post> result = postRepository.findByUserIdInAndTypeNot(userIds, PostType.STORY, pageable);
        List<PostResponse> postResponseList = toPostResponses(result.getContent());
        return new PostPageResponse(postResponseList, page, result.hasNext());
    }

    public LikeResponse like(Long id) {
        Post post = postRepository.findById(id).orElseThrow(() -> new PostNotFoundException("Post not found"));
        User user = userService.currentUser();
        PostLike like = new PostLike();
        like.setUser(user);
        like.setPost(post);
        try {
            postLikeRepository.save(like);
        } catch (DataIntegrityViolationException ignored) {
        }
        return new LikeResponse(postLikeRepository.countByPostId(id), true);
    }

    public LikeResponse unlike(Long id) {
        Optional<PostLike> like = postLikeRepository.findByUserIdAndPostId(SecurityUtils.currentUserId(), id);
        if (like.isPresent()) {
            postLikeRepository.delete(like.get());
        }
        return new LikeResponse(postLikeRepository.countByPostId(id), false);
    }

    public PostPageResponse userPosts(String username, int page, int size) {
        User user = userService.getByUsername(username);
        Pageable pageable = PageRequest.of(page, Math.min(size, 50), Sort.by("createdAt").descending());
        Slice<Post> result = postRepository.findByUserIdAndTypeNot(user.getId(), PostType.STORY, pageable);
        List<PostResponse> postResponseList = toPostResponses(result.getContent());
        return new PostPageResponse(postResponseList, page, result.hasNext());
    }

    public PostPageResponse reels(int page, int size) {
        Pageable pageable = PageRequest.of(page, Math.min(size, 50), Sort.by("createdAt").descending());
        Slice<Post> result = postRepository.findByType(PostType.REEL, pageable);
        List<PostResponse> postResponseList = toPostResponses(result.getContent());
        return new PostPageResponse(postResponseList, page, result.hasNext());
    }

    public List<StoryGroupResponse> stories() {
        Long myId = SecurityUtils.currentUserId();
        List<Follow> follows = followRepository.findByFollowerId(myId);
        List<Long> userIds = new ArrayList<>(follows.stream().map(x -> x.getFollowee().getId()).toList());
        userIds.add(myId);
        List<Post> stories = postRepository.findByUserIdInAndTypeAndExpiresAtAfter(userIds, PostType.STORY, LocalDateTime.now(), Sort.by("CreatedAt").descending());
        Map<Long, StoryGroupResponse> groups = new LinkedHashMap<>();
        for (Post story : stories) {
            User user = story.getUser();
            if (!groups.containsKey(user.getId())) {
                groups.put(user.getId(), new StoryGroupResponse(user.getId(), user.getUsername(), new ArrayList<>()));
            }
            groups.get(user.getId()).stories().add(toStoryResponse(story));
        }
        return new ArrayList<>(groups.values());
    }

    private StoryResponse toStoryResponse(Post post) {
        return new StoryResponse(
                post.getId(),
                s3Service.getPresignedUrl(post.getMediaKey()),
                post.getCreatedAt(),
                s3Service.contentTypeOf(post.getMediaKey())
        );
    }

    public PostPageResponse search(String q, int page, int size) {
        Pageable pageable = PageRequest.of(page, Math.min(size, 50));
        Page<PostDocument> result = postSearchRepository.search(q, pageable);
        List<Long> ids = result.getContent().stream().map(PostDocument::getId).toList();
        Map<Long, Post> posts = new HashMap<>();
        for (Post post : postRepository.findByIdIn(ids)) {
            posts.put(post.getId(), post);
        }
        // Keep Elasticsearch's relevance order, and skip hits whose post no longer exists.
        List<Post> ordered = ids.stream().map(posts::get).filter(Objects::nonNull).toList();
        List<PostResponse> postResponseList = toPostResponses(ordered);
        return new PostPageResponse(postResponseList, page, result.hasNext());
    }
}
