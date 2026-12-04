package com.campus.library.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.campus.library.entity.RecommendationSnapshot;
import java.util.UUID;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface RecommendationSnapshotMapper extends BaseMapper<RecommendationSnapshot> {

    /**
     * 按快照 ID 读取（UUID 主键显式 @Param，避免 MyBatis 将 UUID 当 Bean 解析属性）。
     */
    @Select("SELECT * FROM recommendation_snapshot WHERE snapshot_id = #{snapshotId}")
    RecommendationSnapshot selectBySnapshotId(@Param("snapshotId") UUID snapshotId);
}
