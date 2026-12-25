using System.Text.Json;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests;

public class JsonTextTests
{
    [Theory]
    [InlineData("""{"a":"\ud800"}""", """{"a":"\ufffd"}""")]
    [InlineData("""{"a":"\uDC00"}""", """{"a":"\ufffd"}""")]
    [InlineData("""{"\uD800":1}""", """{"\ufffd":1}""")]
    [InlineData("""{"a":["\ud800",{"\udfff":"x"}]}""", """{"a":["\ufffd",{"\ufffd":"x"}]}""")]
    [InlineData("""["\ud800\ud83c\udf31"]""", """["\ufffd\ud83c\udf31"]""")]
    [InlineData("""["\ud83c\udf31\udf31"]""", """["\ud83c\udf31\ufffd"]""")]
    [InlineData("""["\udf31\ud83c"]""", """["\ufffd\ufffd"]""")]
    [InlineData("""["\ud800\n\udc00"]""", """["\ufffd\n\ufffd"]""")]
    [InlineData("""["\ud800\\udc00"]""", """["\ufffd\\udc00"]""")]
    [InlineData("""["\\\ud800"]""", """["\\\ufffd"]""")]
    public void Each_half_becomes_the_replacement_character(string json, string expected)
    {
        Assert.Throws<JsonException>(() => JsonSerializer.Serialize(JsonElement.Parse(json)));

        Assert.False(JsonText.IsWhole(json));
        Assert.Equal(expected, JsonText.Repaired(json));
        JsonSerializer.Serialize(JsonElement.Parse(expected));
    }

    [Theory]
    [InlineData("""{"a":"\ud83c\udf31 🌱 æ \u00e6"}""")]
    [InlineData("""["\\ud800","\\\\ud800","\\"]""")]
    [InlineData("""["ud800 d800","\"\/\b\f\n\r\t\u0000\uffff\ud7ff\ue000"]""")]
    [InlineData("""1""")]
    public void Json_that_can_be_written_is_left_alone(string json)
    {
        JsonSerializer.Serialize(JsonElement.Parse(json));

        Assert.True(JsonText.IsWhole(json));
        Assert.Same(json, JsonText.Repaired(json));
    }

    // The scan stands in for writing the record once, so it has to say the same as the writer does
    [Fact]
    public void It_agrees_with_the_writer_for_any_mix_of_escapes()
    {
        string[] parts = ["\\ud83c", "\\uDF31", "\\\\", "\\n", "\\u0041", "u", "d800", "🌱", "\\\""];
        var random = new Random(1);
        for (var i = 0; i < 5000; i++)
        {
            var text = string.Concat(Enumerable.Range(0, random.Next(1, 7)).Select(_ => parts[random.Next(parts.Length)]));
            var json = random.Next(2) == 0 ? $"[\"{text}\"]" : $"{{\"{text}\":1}}";
            Assert.True(Writes(json) == JsonText.IsWhole(json), json);
            Assert.True(Writes(JsonText.Repaired(json)), json);
        }

        static bool Writes(string json)
        {
            try
            {
                JsonSerializer.Serialize(JsonElement.Parse(json));
                return true;
            }
            catch (JsonException)
            {
                return false;
            }
        }
    }
}
