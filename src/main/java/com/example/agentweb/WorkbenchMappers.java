package com.example.agentweb;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Select;

import java.util.List;

final class WorkbenchMappers {
    private WorkbenchMappers() {}

    // Both tables have composite keys. Select and mutate rows using their full session scope.
    @TableName("workbench_event")
    record EventRow(String userId, String sessionId, long revision, String snapshot) {}

    interface Events extends BaseMapper<EventRow> {}

    record CheckpointRow(long revision, String checkpoint) {}

    interface Sessions {
        @Select("SELECT user_id, session_id FROM workbench_session")
        List<SessionKey> keys();

        @Select("SELECT revision, checkpoint FROM workbench_session WHERE user_id=#{userId} AND session_id=#{sessionId}")
        CheckpointRow checkpoint(SessionKey key);

        @Insert("""
                INSERT INTO workbench_session(user_id, session_id, revision, checkpoint)
                VALUES(#{key.userId}, #{key.sessionId}, #{revision}, #{json})
                ON CONFLICT(user_id, session_id) DO UPDATE SET revision=excluded.revision, checkpoint=excluded.checkpoint
                """)
        int saveCheckpoint(WorkbenchStore.Checkpoint state);
    }
}
