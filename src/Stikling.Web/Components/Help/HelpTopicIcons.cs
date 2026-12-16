using Microsoft.AspNetCore.Components;
using Stikling.Core.Help;
using Stikling.Web.Services;

namespace Stikling.Web.Components.Help;

/// <summary>The stroked icon that leads each Help topic's row, drawn from the app's own icons.</summary>
public static class HelpTopicIcons
{
    public static RenderFragment Of(string topicId) => builder => builder.AddContent(0, Icon(topicId));

    private static MarkupString Icon(string topicId) => topicId switch
    {
        HelpBook.Start => Icons.Sprout,
        HelpBook.Data => Icons.Cloud,
        HelpBook.Today => Icons.Checklist,
        HelpBook.Care => Icons.Drop,
        HelpBook.Plants => Icons.Sprig,
        HelpBook.Rooms => Icons.Home,
        HelpBook.History => Icons.Photo,
        HelpBook.Propagations => Icons.Scissors,
        HelpBook.Pests => Icons.Pest,
        HelpBook.Supplies => Icons.Pot,
        HelpBook.Names => Icons.Tag,
        HelpBook.Buying => Icons.Heart,
        HelpBook.Sharing => Icons.Swap,
        _ => Icons.Question
    };
}
