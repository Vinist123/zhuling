package com.vinist.test;

import com.vinist.caseflow.session.SessionServiceImpl;
import com.vinist.domain.agent.adapter.repository.IMessageRepository;
import com.vinist.domain.agent.adapter.repository.ISessionRepository;
import com.vinist.domain.agent.model.ChatTarget;
import com.vinist.domain.agent.model.ChatTargetType;
import com.vinist.domain.agent.model.entity.MessageEntity;
import com.vinist.domain.agent.model.entity.SessionEntity;
import com.vinist.domain.agent.model.entity.SessionPage;
import com.vinist.domain.agent.service.IChatTargetService;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 会话缓存回归：关闭会话后不能继续从本地缓存返回旧的 active 状态。
 */
class SessionServiceImplTest {

    @Test
    void closeSessionShouldInvalidateCacheSoGetSessionReturnsClosedStatus() {
        InMemorySessionRepository sessionRepository = new InMemorySessionRepository();
        InMemoryMessageRepository messageRepository = new InMemoryMessageRepository();
        IChatTargetService chatTargetService = new IChatTargetService() {
            @Override
            public List<ChatTarget> listTargets() {
                return List.of();
            }

            @Override
            public ChatTarget getRequired(ChatTargetType type, String id) {
                return ChatTarget.builder()
                        .id(id)
                        .type(type)
                        .name(id)
                        .status("AVAILABLE")
                        .build();
            }
        };
        SessionServiceImpl service = new SessionServiceImpl(
                sessionRepository, messageRepository, chatTargetService);

        String sessionId = service.createSession(
                "music-agent", ChatTargetType.AGENT, "user-1", "测试会话").block();
        assertNotNull(sessionId);

        // 首次查询将 active 状态的会话写入内存缓存
        SessionEntity beforeClose = service.getSession(sessionId).block();
        assertNotNull(beforeClose);
        assertEquals("active", beforeClose.getStatus());

        service.closeSession(sessionId).block();

        SessionEntity afterClose = service.getSession(sessionId).block();
        assertNotNull(afterClose);
        assertEquals("closed", afterClose.getStatus(), "关闭后应重新读取到 closed 状态，而不是命中旧缓存");
    }

    private static final class InMemorySessionRepository implements ISessionRepository {

        private final Map<String, SessionEntity> store = new HashMap<>();

        @Override
        public Mono<String> save(SessionEntity session) {
            String id = session.getId() != null ? session.getId() : UUID.randomUUID().toString();
            session.setId(id);
            store.put(id, copy(session));
            return Mono.just(id);
        }

        @Override
        public Mono<SessionEntity> getById(String sessionId) {
            return Mono.justOrEmpty(store.get(sessionId)).map(this::copy);
        }

        @Override
        public Mono<SessionEntity> getByTargetIdAndTypeAndUserId(String targetId,
                                                                 ChatTargetType targetType,
                                                                 String userId) {
            return Mono.empty();
        }

        @Override
        public Mono<List<SessionEntity>> listByUserId(String userId) {
            return Mono.just(List.of());
        }

        @Override
        public Mono<SessionPage> listPageByUserId(String userId, String targetId, String status,
                                                  int page, int pageSize) {
            return Mono.just(new SessionPage(List.of(), 0L, page, pageSize));
        }

        @Override
        public Mono<Void> update(SessionEntity session) {
            SessionEntity existing = store.get(session.getId());
            if (existing != null) {
                if (session.getTargetId() != null) existing.setTargetId(session.getTargetId());
                if (session.getTargetType() != null) existing.setTargetType(session.getTargetType());
                if (session.getUserId() != null) existing.setUserId(session.getUserId());
                if (session.getTitle() != null) existing.setTitle(session.getTitle());
                if (session.getStatus() != null) existing.setStatus(session.getStatus());
                if (session.getMessageCount() != null) existing.setMessageCount(session.getMessageCount());
                if (session.getCreatedAt() != null) existing.setCreatedAt(session.getCreatedAt());
                if (session.getUpdatedAt() != null) existing.setUpdatedAt(session.getUpdatedAt());
            }
            return Mono.empty();
        }

        @Override
        public Mono<Void> deleteById(String sessionId) {
            store.remove(sessionId);
            return Mono.empty();
        }

        @Override
        public Mono<Void> incrementMessageCount(String sessionId) {
            SessionEntity existing = store.get(sessionId);
            if (existing != null) {
                existing.setMessageCount((existing.getMessageCount() == null ? 0 : existing.getMessageCount()) + 1);
            }
            return Mono.empty();
        }

        private SessionEntity copy(SessionEntity source) {
            return SessionEntity.builder()
                    .id(source.getId())
                    .targetId(source.getTargetId())
                    .targetType(source.getTargetType())
                    .userId(source.getUserId())
                    .title(source.getTitle())
                    .status(source.getStatus())
                    .messageCount(source.getMessageCount())
                    .createdAt(source.getCreatedAt())
                    .updatedAt(source.getUpdatedAt())
                    .build();
        }
    }

    private static final class InMemoryMessageRepository implements IMessageRepository {

        @Override
        public Mono<String> save(MessageEntity message) {
            return Mono.just(UUID.randomUUID().toString());
        }

        @Override
        public Mono<MessageEntity> getById(String messageId) {
            return Mono.empty();
        }

        @Override
        public Flux<MessageEntity> listBySessionId(String sessionId) {
            return Flux.empty();
        }

        @Override
        public Mono<Void> batchSave(List<MessageEntity> messages) {
            return Mono.empty();
        }

        @Override
        public Mono<Void> deleteBySessionId(String sessionId) {
            return Mono.empty();
        }

        @Override
        public Mono<Void> updateMetadata(String messageId, Map<String, Object> metadata) {
            return Mono.empty();
        }
    }
}

