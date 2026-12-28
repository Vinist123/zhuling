package com.vinist.test;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisMapperBuilderAssistant;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.vinist.domain.agent.model.entity.SessionPage;
import com.vinist.infrastructure.adapter.repository.SessionRepositoryImpl;
import com.vinist.infrastructure.dao.SessionDao;
import com.vinist.infrastructure.dao.po.SessionPO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 会话分页查询回归：可选筛选条件为空时，列表与总数查询必须使用同一组条件。
 */
class SessionRepositoryImplTest {

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(
                new MybatisMapperBuilderAssistant(new MybatisConfiguration(), ""), SessionPO.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPageWithoutOptionalFiltersShouldCountOnlyByUserId() {
        SessionDao sessionDao = mock(SessionDao.class);
        when(sessionDao.selectList(any())).thenReturn(List.of());
        when(sessionDao.selectCount(any())).thenReturn(7L);

        SessionRepositoryImpl repository = new SessionRepositoryImpl(sessionDao);
        SessionPage page = repository.listPageByUserId("user-1", null, null, 2, 10).block();

        assertNotNull(page);
        assertEquals(7L, page.total(), "总数应来自无过滤条件的 COUNT 查询，而不是被空筛选条件筛成 0");
        assertEquals(2, page.page());
        assertEquals(10, page.pageSize());

        ArgumentCaptor<Wrapper<SessionPO>> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(sessionDao).selectCount(countCaptor.capture());
        LambdaQueryWrapper<SessionPO> countWrapper = (LambdaQueryWrapper<SessionPO>) countCaptor.getValue();
        String sqlSegment = countWrapper.getSqlSegment();
        Map<String, Object> params = countWrapper.getParamNameValuePairs();
        assertTrue(params.containsValue("user-1"), "COUNT 查询应包含 userId 条件: " + params);
        assertTrue(params.values().stream().allMatch(Objects::nonNull),
                "未传入的 targetId/status 不应作为 null 条件进入 COUNT 查询: " + params);
        assertFalse(sqlSegment.contains("target_id"), "未筛选 targetId 时不应拼接 target_id 条件: " + sqlSegment);
        assertFalse(sqlSegment.contains("status"), "未筛选 status 时不应拼接 status 条件: " + sqlSegment);
    }

    @Test
    @SuppressWarnings("unchecked")
    void listPageWithOptionalFiltersShouldIncludeThemInCount() {
        SessionDao sessionDao = mock(SessionDao.class);
        when(sessionDao.selectList(any())).thenReturn(List.of());
        when(sessionDao.selectCount(any())).thenReturn(3L);

        SessionRepositoryImpl repository = new SessionRepositoryImpl(sessionDao);
        SessionPage page = repository.listPageByUserId("user-1", "music-agent", "active", 1, 50).block();

        assertNotNull(page);
        assertEquals(3L, page.total());

        ArgumentCaptor<Wrapper<SessionPO>> countCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(sessionDao).selectCount(countCaptor.capture());
        LambdaQueryWrapper<SessionPO> countWrapper = (LambdaQueryWrapper<SessionPO>) countCaptor.getValue();
        String sqlSegment = countWrapper.getSqlSegment();
        Map<String, Object> params = countWrapper.getParamNameValuePairs();
        assertTrue(params.containsValue("user-1"));
        assertTrue(params.containsValue("music-agent"));
        assertTrue(params.containsValue("active"));
        assertTrue(sqlSegment.contains("target_id"), "筛选 targetId 时应拼接条件: " + sqlSegment);
        assertTrue(sqlSegment.contains("status"), "筛选 status 时应拼接条件: " + sqlSegment);
    }
}

