"""从同一次课程模拟的五份 CSV 复算全部竞赛名次及指标。"""
import csv
import sys
from collections import Counter, defaultdict
from decimal import Decimal, localcontext
from pathlib import Path
from statistics import stdev


def verify(folder):
    def read(name):
        with (folder / name).open(encoding="utf-8-sig", newline="") as stream:
            return list(csv.DictReader(stream))

    ranks = read("ranking.csv")
    volumes = Counter()
    for trade in read("trades.csv"):
        for side in ("买方agent", "卖方agent"):
            volumes[trade[side]] += int(trade["数量"])
    samples = defaultdict(list)
    for row in read("equity-samples.csv"):
        samples[row["agent"]].append(Decimal(row["采样权益"]))
    actual = read("awards.csv")
    expected = {}
    with localcontext() as context:
        context.prec = 50
        for row in ranks:
            who = row["agent"]
            equity = samples[who]
            if not equity:
                raise ValueError(f"{who} 缺少开盘采样")
            returns = [(b-a)/a for a,b in zip(equity, equity[1:]) if a > 0]
            deviation = stdev(returns) if len(returns) >= 2 else 0
            sharpe = sum(returns) / len(returns) / deviation if deviation else None
            rate = Decimal(row["收益率"])
            expected["最高收益率", who] = rate
            expected["最佳夏普比率", who] = sharpe
            expected["最低最大回撤", who] = Decimal(row["最大回撤%"])
            expected["最活跃交易员", who] = Decimal(volumes[who])
            if who.startswith("ai-"):  # 课程开局 SimulationRunner 分配的 AI 账户编号
                expected["最佳AI策略", who] = rate
    seen = set()
    for row in actual:
        key = row["奖项"], row["agent"]
        value = expected[key]
        if key in seen:
            raise ValueError(f"重复奖项 {key}")
        seen.add(key)
        if value is None:
            if row["指标值"] or row["名次"]:
                raise ValueError(f"无波动或样本不足仍给出排名 {key}")
            continue
        if abs(Decimal(row["指标值"]) - value) > max(1, abs(value)) * Decimal("1e-28"):
            raise ValueError(f"{key} 指标不符")
        smaller_wins = key[0] == "最低最大回撤"
        place = 1 + sum((other < value if smaller_wins else other > value)
                        for (category, _), other in expected.items() if category == key[0] and other is not None)
        if place != int(row["名次"]):
            raise ValueError(f"{key} 应排第 {place}")
    if not expected or seen != expected.keys():
        raise ValueError("分项排名缺失")
    return len(actual)


if __name__ == "__main__":
    print(f"verified {verify(Path(sys.argv[1]))} award rows")
