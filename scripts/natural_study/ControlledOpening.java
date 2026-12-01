import java.nio.file.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.web.*;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;

/** 正常工厂开局和三个真实只读投影；不启动人物调度。 */
public class ControlledOpening {
  public static void main(String[] args) throws Exception {
    Path out=Path.of(args[0]);Files.createDirectory(out);
    try (var routes=SceneRoutes.open(out.resolve("routes"));var host=new WorldWebHost(
        ()->{var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(out.resolve("world.journal"));
             return new WorldWebHost.Opened(w,w.profile().manifest().runId());},routes,
        (WorldWebHost.DecisionProvider)(call,timeout)->{throw new AssertionError("unexpected provider call");})) {
      var mapper=new ObjectMapper();var r=mapper.createObjectNode().put("scope","controlled opening; zero decisions").put("httpCalls",0);
      r.set("admin",mapper.valueToTree(host.adminView()));
      r.set("live",mapper.valueToTree(host.liveStatus()));
      r.set("autonomy",mapper.valueToTree(host.autonomyStatus()));
      mapper.writerWithDefaultPrettyPrinter().writeValue(out.resolve("result.json").toFile(),r);
    }
  }
}
