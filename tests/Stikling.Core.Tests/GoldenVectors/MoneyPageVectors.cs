using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Sellers;
using Stikling.Core.Spending;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void The_money_page_adds_each_calendar_year_before_formatting_its_amounts() =>
        Check("money-page.json", "Money.ByYear and MoneyYear build every line and total. Labels.Money uses 0.## with no currency.", MoneyPage.Cases());

    private static class MoneyPage
    {
        public static List<Case> Cases()
        {
            var cases = new List<Case>();
            var bought = Id(101);
            var order = Id(102);
            var cutting = Id(103);
            var pollen = Id(104);
            var lot = Id(105);
            const string instant = "2025-12-31T23:30:00Z";
            foreach (var culture in new[] { "en-GB", "da-DK" })
            {
                Add("Empty " + culture, culture, 0, []);
                Add("Every source, one plant per price and each kind of sale " + culture, culture, 1, new()
                {
                    ["plants"] = [new { id=bought, nickname="Clover", pricePaid="123.345", acquiredOn="2025-12", status="Sold", soldPrice=16.005m, updatedAt=instant },
                        new { id=Id(201), nickname="Fern", livesElsewhere=true, pricePaid=999, status="Sold", soldPrice=2, statusSince="2023-02-01" },
                        new { id=Id(202), pricePaid=999, deletedAt=instant }],
                    ["orders"] = [new { id=order, orderedOn="2025-12-31", shipping=7.999m }],
                    ["orderItems"] = [new { id=Id(110), orderId=order, plantId=bought, name="Already counted", price=123.345m },
                        new { id=Id(111), orderId=order, name="In transit", price=9.005m, propagationId=cutting },
                        new { id=Id(112), orderId=order, didNotCome=true, price=500 },
                        new { id=Id(113), orderId=Id(299), price=500 }],
                    ["supplyEntries"] = [new { id=Id(114), supplyId=Id(210), kind="Bought", price=1.005m, at=instant },
                        new { id=Id(115), supplyId=Id(210), kind="Counted", price=999, at=instant }],
                    ["shoppingItems"] = [new { id=Id(116), text="Fine gravel", price=0.005m, boughtAt=instant }, new { id=Id(117), price=999 }],
                    ["propagations"] = [new { id=cutting, nickname="Mint" }],
                    ["timeline"] = [new { id=Id(118), subjectType="Propagation", subjectId=cutting, price=3.004m, occurredAt=instant, @event="GaveAway" },
                        new { id=Id(119), subjectType="Plant", subjectId=bought, occurredAt="2024-12-31T04:05:00Z", text="note\nStatus: Sold (was Active)" },
                        new { id=Id(120), subjectType="Plant", subjectId=bought, occurredAt=instant, text="Status: Solgt (tidligere aktiv)" }],
                    ["promises"] = [new { id=Id(121), state="Sold", of="SeedLot", subjectId=lot, price=4.5m, madeOn="2024-04-04" },
                        new { id=Id(122), state="Sold", of="Pollen", subjectId=pollen, price=1.5m, madeOn="2024-04-04", stateSince="2026-03-03" },
                        new { id=Id(123), state="Sold", of="Propagation", subjectId=cutting, price=999, madeOn="2024-04-04" }]
                });
                Add("Same-day ordering, whole and fractional purchases and fallback dates " + culture, culture, -3, new()
                {
                    ["plants"] = [new { id=Id(1), nickname="Zulu", pricePaid=11.125m, createdAt="2026-01-01T01:00:00Z" },
                        new { id=Id(3), nickname="Zulu", pricePaid=11.125m, acquiredOn="2025-12-31" },
                        new { id=Id(2), nickname="Aloe", pricePaid=11.125m, acquiredOn="2025-12-31" },
                        new { id=Id(4), nickname="Mint", pricePaid=0.001m, acquiredOn="2026" },
                        new { id=Id(6), nickname="Basil", pricePaid=0.004m, acquiredOn="2026" },
                        new { id=Id(5), nickname="Fern", status="Sold", soldPrice=22.50m, updatedAt="2026-01-01T00:01:00Z" }]
                });
                Add("A fast clock puts the last edit in the next local year " + culture, culture, 1, new()
                {
                    ["plants"] = [new { id=Id(7), nickname="Fern", status="Sold", soldPrice=20, updatedAt="2026-12-31T23:30:00Z" }]
                });
                Add("Culture sorts punctuation before breaking ties by id " + culture, culture, 0, new()
                {
                    ["plants"] = new[] { "A_B", "A-B", "A.B", "A/B", "A B", "AB", "A'B", "A,B", "A:B", "A;B", "A!B", "A?B", "A(B", "A)B", "A[B", "A]B", "A{B", "A}B", "A@B", "A*B", "A&B", "A#B", "A%B", "A+B", "A=B", "A~B", "A$B", "A\\B", "A^B", "A|B", "A<B", "A>B", "A`B", "A\"B", "A", "Ål", "Aal", "Æble", "Øl", "Zebra", "Al", "Ál" }
                        .Select((nickname,index) => (object)new { id=Id(300+index), nickname, pricePaid=12, acquiredOn="2025-01-01" }).ToArray()
                });
                Add("Absent value fields keep their defaults " + culture, culture, 0, new()
                {
                    ["orders"] = [new { id=order, shipping=12 }],
                    ["plants"] = [new { id=bought, nickname="Plant", pricePaid=12, acquiredOn="2025", statusSince=(string?)null }],
                    ["orderItems"] = [new { id=Id(110), orderId=order, price=12, plantId=(Guid?)null }]
                });
                Add("An explicit null order date is unreadable " + culture, culture, 0, new()
                {
                    ["orders"] = [new { id=order, shipping=12, orderedOn=(string?)null }]
                }, reject:true);
                Add("An explicit null elsewhere flag is unreadable " + culture, culture, 0, new()
                {
                    ["plants"] = [new { id=bought, pricePaid=12, livesElsewhere=(bool?)null, acquiredOn="2025" }]
                }, reject:true);
                Add("An explicit null delivery flag is unreadable " + culture, culture, 0, new()
                {
                    ["orders"] = [new { id=order, orderedOn="2025-01-01" }],
                    ["orderItems"] = [new { id=Id(110), orderId=order, price=12, didNotCome=(bool?)null }]
                }, reject:true);
                Add("An explicit null promise date is unreadable " + culture, culture, 0, new()
                {
                    ["promises"] = [new { id=Id(121), state="Sold", of="SeedLot", subjectId=lot, price=12, madeOn=(string?)null }]
                }, reject:true);
                Add("An order goes by its seller, a removed one's last name, or the name kept on it " + culture, culture, 0, new()
                {
                    ["sellers"] = [new { id=Id(401), name="Shop" },
                        new { id=Id(402), name="Old  shop", deletedAt=instant },
                        new { id=Id(403), deletedAt=instant },
                        new { id=Id(404), name="Merged shop", deletedAt=instant, mergedIntoId=Id(401) },
                        new { id=Id(405), name="Merged into the old one", deletedAt=instant, mergedIntoId=Id(402) }],
                    ["orders"] = [new { id=Id(411), orderedOn="2025-09-01", shipping=1, sellerName="Typed one" },
                        new { id=Id(412), orderedOn="2025-09-02", shipping=2, sellerName="  Only   typed " },
                        new { id=Id(413), orderedOn="2025-09-03", shipping=3, sellerName="shop" },
                        new { id=Id(414), orderedOn="2025-09-04", shipping=4, sellerId=Id(401), sellerName="Typed four" },
                        new { id=Id(415), orderedOn="2025-09-05", shipping=5, sellerId=Id(402), sellerName="Typed five" },
                        new { id=Id(416), orderedOn="2025-09-06", shipping=6, sellerId=Id(403), sellerName="Typed six" },
                        new { id=Id(417), orderedOn="2025-09-07", shipping=7, sellerId=Id(499), sellerName="Typed seven" },
                        new { id=Id(418), orderedOn="2025-09-08", shipping=8, sellerId=Id(404), sellerName="Typed eight" },
                        new { id=Id(419), orderedOn="2025-09-09", shipping=9, sellerId=Id(405), sellerName="Typed nine" },
                        new { id=Id(420), orderedOn="2025-09-10", shipping=10 }]
                });
                Add("Significant digits aren't lost near the decimal limit " + culture, culture, 0, new()
                {
                    ["orders"] = [new { id=order, orderedOn="2025-06-07", shipping="12345678901234567890123456.998" }],
                    ["plants"] = [new { id=bought, nickname="Small", pricePaid=0.006m, acquiredOn="2025" }]
                });
            }
            return cases;

            void Add(string name, string culture, int offsetHours, Dictionary<string, object[]> stored, bool reject = false)
            {
                var current = CultureInfo.GetCultureInfo(culture);
                CultureInfo.CurrentCulture = current;
                CultureInfo.CurrentUICulture = current;
                T[] Rows<T>(string kind) => (stored.GetValueOrDefault(kind) ?? []).Select(x => Read<T>(Json(x))).ToArray();
                var names = culture == "da-DK" ? new[] { "Sold", "Solgt" } : ["Sold"];
                IReadOnlyList<MoneyYear> Calculate() => Stikling.Core.Spending.Money.ByYear(Rows<Plant>("plants"), Rows<Order>("orders"), Rows<OrderItem>("orderItems"),
                    Rows<SupplyEntry>("supplyEntries"), Rows<ShoppingItem>("shoppingItems"), Rows<TimelineEntry>("timeline"),
                    Rows<Propagation>("propagations"), new DateOnly(2026, 1, 1), t => DateOnly.FromDateTime(t.ToOffset(TimeSpan.FromHours(offsetHours)).DateTime),
                    orderName:o => new SellerList(Rows<Seller>("sellers")).ShownName(o.SellerId,o.SellerName), soldLabels:names, promises:Rows<Promise>("promises"));
                if (reject)
                {
                    Assert.Throws<JsonException>(() => Calculate());
                    cases.Add(new Case(name,new { stored, culture, offsetHours },null));
                    return;
                }
                var years = Calculate();
                object Value(decimal n) => new { exact=n.ToString("0.############################", CultureInfo.InvariantCulture), shown=n.ToString("0.##",current) };
                var expected = years.Select(y => new { y.Year, spent=Value(y.Spent), plants=Value(y.Plants), shipping=Value(y.Shipping),
                    supplies=Value(y.Supplies), other=Value(y.Other), broughtIn=Value(y.BroughtIn),
                    lines=y.Lines.Select(l=>new { l.Date, l.Name, amount=Value(l.Amount), l.Part, l.Link, l.LinkId }).ToArray() }).ToArray();
                cases.Add(new Case(name,new { stored, culture, offsetHours },expected));
            }
        }
    }
}
