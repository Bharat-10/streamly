package com.bharat.streamly.repository;

import com.bharat.streamly.entity.Post;
import com.bharat.streamly.entity.PostType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface PostRepository extends JpaRepository<Post, Long> {

    Page<Post> findByTypeNot(PostType type, Pageable pageable);
    // @EntityGraph loads each post's author in the same query (no extra SELECT per post).
    // Slice instead of Page: only "is there a next page?" is needed, so no COUNT(*) query.
    @EntityGraph(attributePaths = "user")
    Slice<Post> findByType(PostType type, Pageable pageable);

    long countByUserIdAndTypeNot(Long userId, PostType type);

    @EntityGraph(attributePaths = "user")
    Slice<Post> findByUserIdAndTypeNot(Long id, PostType postType, Pageable pageable);

    @EntityGraph(attributePaths = "user")
    Slice<Post> findByUserIdInAndTypeNot(List<Long> userIds, PostType postType, Pageable pageable);

    @EntityGraph(attributePaths = "user")
    List<Post> findByIdIn(Collection<Long> ids);

    @EntityGraph(attributePaths = "user")
    List<Post> findByUserIdInAndTypeAndExpiresAtAfter(List<Long> userIds, PostType postType, LocalDateTime now, Sort sort);
}