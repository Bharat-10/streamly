package com.bharat.streamly.service;

import com.bharat.streamly.dto.CommentResponse;
import com.bharat.streamly.entity.Comment;
import com.bharat.streamly.entity.Post;
import com.bharat.streamly.entity.User;
import com.bharat.streamly.exception.CommentNotFoundException;
import com.bharat.streamly.exception.ForbiddenException;
import com.bharat.streamly.exception.PostNotFoundException;
import com.bharat.streamly.repository.CommentRepository;
import com.bharat.streamly.repository.PostRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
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
class CommentServiceTest {

    private static final Long ME = 1L;

    @Mock private PostRepository postRepository;
    @Mock private CommentRepository commentRepository;
    @Mock private UserService userService;

    @InjectMocks
    private CommentService commentService;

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

    private static Comment comment(Long id, User author) {
        Comment comment = new Comment();
        comment.setId(id);
        comment.setUser(author);
        comment.setText("nice");
        return comment;
    }

    @Test
    void create_savesCommentByCurrentUserOnThePost() {
        Post post = new Post();
        post.setId(5L);
        User me = user(ME, "bharat");
        when(postRepository.findById(5L)).thenReturn(Optional.of(post));
        when(userService.currentUser()).thenReturn(me);
        when(commentRepository.save(any(Comment.class))).thenAnswer(inv -> inv.getArgument(0));

        CommentResponse response = commentService.create(5L, "great shot");

        ArgumentCaptor<Comment> saved = ArgumentCaptor.forClass(Comment.class);
        verify(commentRepository).save(saved.capture());
        assertThat(saved.getValue().getPost()).isSameAs(post);
        assertThat(saved.getValue().getUser()).isSameAs(me);
        assertThat(response.text()).isEqualTo("great shot");
        assertThat(response.username()).isEqualTo("bharat");
    }

    @Test
    void create_onMissingPost_throwsNotFound() {
        when(postRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> commentService.create(99L, "hi")).isInstanceOf(PostNotFoundException.class);
        verify(commentRepository, never()).save(any());
    }

    @Test
    void delete_ownComment_isAllowed() {
        Comment mine = comment(7L, user(ME, "bharat"));
        when(commentRepository.findById(7L)).thenReturn(Optional.of(mine));

        commentService.delete(7L);

        verify(commentRepository).delete(mine);
    }

    @Test
    void delete_someoneElsesComment_isForbidden() {
        Comment theirs = comment(8L, user(2L, "friend"));
        when(commentRepository.findById(8L)).thenReturn(Optional.of(theirs));

        assertThatThrownBy(() -> commentService.delete(8L)).isInstanceOf(ForbiddenException.class);
        verify(commentRepository, never()).delete(any());
    }

    @Test
    void delete_missingComment_throwsNotFound() {
        when(commentRepository.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> commentService.delete(9L)).isInstanceOf(CommentNotFoundException.class);
    }

    @Test
    void list_capsPageSizeAt50_newestFirst() {
        when(commentRepository.findByPostId(eq(5L), any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        commentService.list(5L, 0, 999);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(commentRepository).findByPostId(eq(5L), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(50);
        assertThat(pageable.getValue().getSort().getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.DESC);
    }
}
