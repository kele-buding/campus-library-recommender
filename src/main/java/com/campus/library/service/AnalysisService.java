package com.campus.library.service;

import com.campus.library.dto.BookBorrowStat;
import com.campus.library.entity.Major;
import com.campus.library.exception.ApiException;
import com.campus.library.mapper.LoanMapper;
import com.campus.library.mapper.MajorMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * DU-05 借阅榜与专业推荐（MOD-03 / INT-03）。
 *
 * 只读聚合 loan / book / account，不写流通状态，也不维护任何次数副本：
 * - 借阅榜：每条成功建立的 loan 计 1 次（归还不减），次数降序、book_id 升序取前 10；
 * - 专业推荐：同专业学生（含本人）的累计成功借阅次数，正次数、排除本人在借书目。
 *
 * 允许专业推荐中的可借数量为 0；库存过滤只属于 DU-08 相似推荐。
 */
@Service
public class AnalysisService {

    private static final int RANKING_LIMIT = 10;

    private final LoanMapper loanMapper;
    private final MajorMapper majorMapper;

    public AnalysisService(LoanMapper loanMapper, MajorMapper majorMapper) {
        this.loanMapper = loanMapper;
        this.majorMapper = majorMapper;
    }

    public Map<String, Object> borrowRanking() {
        List<BookBorrowStat> stats = loanMapper.selectBorrowRanking(RANKING_LIMIT);
        List<Map<String, Object>> items = new ArrayList<>(stats.size());
        int rank = 1;
        for (BookBorrowStat stat : stats) {
            Map<String, Object> item = toItem(stat);
            item.put("rank", rank++);
            items.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", items.size());
        return result;
    }

    /**
     * 学生按本人当前专业查询推荐；账号未设置专业时提示联系管理人员。
     */
    public Map<String, Object> majorRecommendation(AuthService.AuthContext actor) {
        Long majorId = actor.majorId();
        if (majorId == null) {
            throw new ApiException(HttpStatus.CONFLICT, "MAJOR_NOT_SET", "当前账号未设置专业，请联系管理人员");
        }
        Major major = majorMapper.selectById(majorId);
        if (major == null) {
            throw new ApiException(HttpStatus.CONFLICT, "MAJOR_NOT_SET", "当前账号专业不存在，请联系管理人员");
        }

        List<BookBorrowStat> stats = loanMapper.selectMajorRecommendations(majorId, actor.actorId());
        List<Map<String, Object>> items = new ArrayList<>(stats.size());
        for (BookBorrowStat stat : stats) {
            items.add(toItem(stat));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("student_id", actor.actorId());
        result.put("major_id", major.getMajorId());
        result.put("major_code", major.getCode());
        result.put("major_name", major.getName());
        result.put("items", items);
        result.put("total", items.size());
        return result;
    }

    private Map<String, Object> toItem(BookBorrowStat stat) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("book_id", stat.getBookId());
        item.put("title", stat.getTitle());
        item.put("available_count", stat.getAvailableCount());
        item.put("borrow_count", stat.getBorrowCount());
        return item;
    }
}
