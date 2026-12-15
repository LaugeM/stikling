using Stikling.Core.Models;

namespace Stikling.Core.Crosses;

public interface ICrossRepository : IRepository<Cross>
{
}

public interface ISeedLotRepository : IRepository<SeedLot>
{
}

public interface IGerminationTestRepository : IRepository<GerminationTest>
{
}
