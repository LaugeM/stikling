using Stikling.Core.Text;

namespace Stikling.Core.Tests;

public class TypedNumberTests
{
    [Theory]
    [InlineData("12.000", true)]
    [InlineData("12,000", true)]
    [InlineData(" 1.000.000 ", true)]
    [InlineData("12,50", false)]
    [InlineData("0,500", false)]
    [InlineData("1234.500", false)]
    [InlineData("12000", false)]
    public void Text_that_may_mean_thousands_is_told_apart(string text, bool grouped) =>
        Assert.Equal(grouped, TypedNumber.LooksGrouped(text));

    [Fact]
    public void A_number_is_shown_without_trailing_zeros_and_with_all_its_decimals()
    {
        Assert.Equal("70", TypedNumber.Show(70.00m));
        Assert.Equal("21" + System.Globalization.CultureInfo.CurrentCulture.NumberFormat.NumberDecimalSeparator + "375", TypedNumber.Show(21.375m));
    }
}
