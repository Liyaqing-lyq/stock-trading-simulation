package edu.cufe.auction.web;

import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CourseCompetitionTest {
    @Test
    void displayedBooksAreBoundedAndSeparatedByRunAndFrame() {
        var cuts = new CourseCompetition.DisplayedCuts();
        var first = edu.cufe.auction.world.WorldExchange.opening();
        var second = edu.cufe.auction.world.WorldExchange.opening();
        cuts.remember("parent", 1, first);
        cuts.remember("child", 1, second);
        assertSame(first, cuts.find("parent", 1));
        assertSame(second, cuts.find("child", 1));
        assertNull(cuts.find("child", 2));
        for (long frame = 2; frame <= 3; frame++) cuts.remember("child", frame, second);
        cuts.remember("parent", 1, first);
        cuts.remember("parent", 4, second);
        assertNull(cuts.find("child", 1));
        assertSame(first, cuts.find("parent", 1));
    }

    @Test
    void ranksAllFiveMetricsWithTiesAndUnavailableValues() {
        var rows = CourseCompetition.standings(List.of(
                entry("b", "0.03", "0.02", null, 11, true),
                entry("c", "-0.2", "0.5", "-1", 0, false),
                entry("a", "0.03", "0.1", "1", 11, true)));
        var gain = rows.stream().filter(r -> r.category().equals("收益率")).toList();
        assertEquals(List.of("a","b","c"),gain.stream().map(CourseCompetition.Row::owner).toList());
        assertEquals(List.of(1,1,3),gain.stream().map(CourseCompetition.Row::rank).toList());
        assertEquals("b",rows.stream().filter(r -> r.category().equals("最大回撤")).findFirst().orElseThrow().owner());
        assertNull(rows.stream().filter(r -> r.category().equals("夏普比率") && r.owner().equals("b")).findFirst().orElseThrow().rank());
        assertEquals(2, rows.stream().filter(r -> r.category().equals("AI 个人收益率")).count());
    }

    @Test
    void newAndReopenedWorldUseOnlyActualLedgerAndModelReceipts(@TempDir Path dir) throws Exception {
        Path journal = dir.resolve("world.journal");
        CourseCompetition.View original;
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            original = CourseCompetition.read(w);
            assertTrue(original.available());
            assertTrue(original.rows().stream().anyMatch(r -> r.owner().equals("investor") && r.name().equals("顾行远")));
            assertTrue(original.rows().stream().anyMatch(r -> r.category().equals("成交股数") && r.value().equals("0")));
            assertFalse(original.rows().stream().anyMatch(r -> r.category().equals("AI 个人收益率")));
            for (String table : List.of("orders","trades","receipts")) {
                var dump = CourseCompetition.export(w,table);
                assertEquals(original.position(),dump.position());
                assertTrue(dump.rows().isEmpty());
            }
        }
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertEquals(original,CourseCompetition.read(w));
        }
    }

    private CourseCompetition.Entry entry(String id,String gain,String dd,String sharpe,long volume,boolean ai) {
        return new CourseCompetition.Entry(id,id,new BigDecimal(gain),new BigDecimal(dd),
                sharpe==null ? null : new BigDecimal(sharpe),BigDecimal.valueOf(volume),ai);
    }
}
