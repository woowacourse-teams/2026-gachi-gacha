package com.gachi.gacha.server.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gachi.gacha.server.comment.application.event.CommentCreatedEvent;
import com.gachi.gacha.server.common.exception.InvalidPageRequestException;
import com.gachi.gacha.server.member.domain.Member;
import com.gachi.gacha.server.member.domain.MemberJpaRepository;
import com.gachi.gacha.server.notification.application.dto.NotificationInfo;
import com.gachi.gacha.server.notification.application.dto.NotificationPageInfo;
import com.gachi.gacha.server.notification.domain.Notification;
import com.gachi.gacha.server.notification.domain.NotificationJpaRepository;
import com.gachi.gacha.server.notification.domain.exception.NotificationNotFoundException;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

@Transactional
@SpringBootTest
class NotificationServiceTest {

    private static final Long TRADE_ID = 10L;

    @Autowired
    private NotificationService notificationService;

    @Autowired
    private NotificationJpaRepository notificationJpaRepository;

    @Autowired
    private MemberJpaRepository memberJpaRepository;

    @Autowired
    private EntityManager entityManager;

    private Member receiver;
    private Member other;

    @BeforeEach
    void setUp() {
        receiver = memberJpaRepository.save(Member.builder().nickname("receiver").build());
        other = memberJpaRepository.save(Member.builder().nickname("other").build());
    }

    @Nested
    @DisplayName("추천 알림 일괄 생성")
    class CreateTradeRecommendationNotifications {

        @Test
        @DisplayName("이미 알림이 있는 회원은 건너뛰고 새로 저장한 알림만 반환한다")
        void skipsExisting() {
            // given
            Notification existing = notificationJpaRepository.saveAndFlush(
                    Notification.ofTradeRecommendation(receiver.getId(), TRADE_ID, "처음 제목"));

            // when
            Map<Long, NotificationInfo> created = notificationService.createTradeRecommendationNotifications(
                    List.of(receiver.getId(), other.getId()), TRADE_ID, "새 제목");

            // then
            assertThat(created).containsOnlyKeys(other.getId());
            assertThat(notificationJpaRepository.findById(existing.getId()))
                    .get().extracting(Notification::getPreview).isEqualTo("처음 제목");
        }

        @Test
        @DisplayName("한 건씩 저장할 때와 같은 값으로 저장한다")
        void savesSameValues() {
            // given
            String longTitle = "가".repeat(120);
            Notification expected = Notification.ofTradeRecommendation(receiver.getId(), TRADE_ID, longTitle);
            LocalDateTime before = LocalDateTime.now().minusSeconds(1);

            // when
            NotificationInfo info = notificationService.createTradeRecommendationNotifications(
                    List.of(receiver.getId()), TRADE_ID, longTitle).get(receiver.getId());

            // then
            entityManager.clear();
            Notification saved = notificationJpaRepository.findById(info.notificationId()).orElseThrow();
            assertThat(saved).usingRecursiveComparison()
                    .ignoringFields("id", "createdAt", "updatedAt").isEqualTo(expected);
            assertThat(saved.getCreatedAt()).isBetween(before, LocalDateTime.now().plusSeconds(1));
            assertThat(saved.getUpdatedAt()).isEqualTo(saved.getCreatedAt());
            assertThat(info.title()).isEqualTo("관심 있을 만한 새 교환글");
            assertThat(info.body()).isEqualTo("가".repeat(100));
        }

        @Test
        @DisplayName("받을 회원이 없으면 저장하지 않는다")
        void emptyReceivers() {
            assertThat(notificationService.createTradeRecommendationNotifications(List.of(), TRADE_ID, "제목")).isEmpty();
        }
    }

    @Nested
    @DisplayName("댓글 알림 생성")
    class CreateCommentNotification {

        @Test
        @DisplayName("받는 회원의 안 읽은 댓글 알림을 저장하고 목록과 같은 문구로 반환한다")
        void createCommentNotification() {
            // given
            CommentCreatedEvent event = new CommentCreatedEvent(TRADE_ID, 1L, other.getId(), "가챠친구", "교환 가능할까요?");

            // when
            NotificationInfo info = notificationService.createCommentNotification(receiver.getId(), event);

            // then
            assertThat(notificationJpaRepository.findById(info.notificationId()))
                    .get()
                    .satisfies(notification -> {
                        assertThat(notification.getReceiverId()).isEqualTo(receiver.getId());
                        assertThat(notification.isRead()).isFalse();
                    });
            assertThat(info.title()).isEqualTo("새 댓글이 달렸어요");
            assertThat(info.body()).isEqualTo("가챠친구: 교환 가능할까요?");
            assertThat(info.tradeId()).isEqualTo(TRADE_ID);
            assertThat(info.commentId()).isEqualTo(1L);
        }
    }

    @Nested
    @DisplayName("알림 목록 조회")
    class GetNotifications {

        @Test
        @DisplayName("내 알림만 최신순으로 페이지 크기만큼 반환하고 다음 페이지 정보를 함께 준다")
        void getNotifications_firstPage() {
            // given
            saveNotification(receiver, 1L);
            Notification second = saveNotification(receiver, 2L);
            Notification third = saveNotification(receiver, 3L);
            saveNotification(other, 4L);

            // when
            NotificationPageInfo page = notificationService.getNotifications(receiver.getId(), null, 2);

            // then
            assertThat(page.notifications())
                    .extracting(NotificationInfo::notificationId)
                    .containsExactly(third.getId(), second.getId());
            assertThat(page.hasNext()).isTrue();
            assertThat(page.nextLastNotificationId()).isEqualTo(second.getId());
        }

        @Test
        @DisplayName("마지막 알림 ID를 넘기면 그보다 이전 알림을 반환한다")
        void getNotifications_nextPage() {
            // given
            Notification first = saveNotification(receiver, 1L);
            Notification second = saveNotification(receiver, 2L);
            saveNotification(receiver, 3L);

            // when
            NotificationPageInfo page = notificationService.getNotifications(receiver.getId(), second.getId(), 2);

            // then
            assertThat(page.notifications())
                    .extracting(NotificationInfo::notificationId)
                    .containsExactly(first.getId());
            assertThat(page.hasNext()).isFalse();
        }

        @Test
        @DisplayName("문구는 작성자 이름과 댓글 미리보기로 만들어 반환한다")
        void getNotifications_message() {
            // given
            saveNotification(receiver, 1L);

            // when
            NotificationInfo info = notificationService.getNotifications(receiver.getId(), null, 20)
                    .notifications()
                    .getFirst();

            // then
            assertThat(info.title()).isEqualTo("새 댓글이 달렸어요");
            assertThat(info.body()).isEqualTo("가챠친구: 교환 가능할까요?");
            assertThat(info.read()).isFalse();
        }

        @Test
        @DisplayName("페이지 크기가 범위를 벗어나면 예외가 발생한다")
        void getNotifications_invalidPageSize() {
            // when & then
            assertThatThrownBy(() -> notificationService.getNotifications(receiver.getId(), null, 101))
                    .isInstanceOf(InvalidPageRequestException.class);
        }
    }

    @Nested
    @DisplayName("읽음 처리")
    class Read {

        @Test
        @DisplayName("내 알림을 읽음 처리하면 안 읽은 수가 줄어든다")
        void read_ownNotification() {
            // given
            Notification notification = saveNotification(receiver, 1L);
            saveNotification(receiver, 2L);

            // when
            notificationService.read(receiver.getId(), notification.getId());

            // then
            assertThat(notificationService.getUnreadCount(receiver.getId())).isEqualTo(1L);
        }

        @Test
        @DisplayName("다른 회원의 알림을 읽음 처리하면 예외가 발생한다")
        void read_othersNotification() {
            // given
            Notification notification = saveNotification(other, 1L);

            // when & then
            assertThatThrownBy(() -> notificationService.read(receiver.getId(), notification.getId()))
                    .isInstanceOf(NotificationNotFoundException.class);
        }

        @Test
        @DisplayName("모두 읽음 처리하면 내 알림만 읽음 상태가 된다")
        void readAll() {
            // given
            saveNotification(receiver, 1L);
            saveNotification(receiver, 2L);
            saveNotification(other, 3L);

            // when
            notificationService.readAll(receiver.getId());

            // then
            assertThat(notificationService.getUnreadCount(receiver.getId())).isZero();
            assertThat(notificationService.getUnreadCount(other.getId())).isEqualTo(1L);
        }
    }

    private Notification saveNotification(final Member notificationReceiver, final Long commentId) {
        return notificationJpaRepository.save(
                Notification.ofComment(notificationReceiver.getId(), TRADE_ID, commentId, "가챠친구", "교환 가능할까요?")
        );
    }
}
