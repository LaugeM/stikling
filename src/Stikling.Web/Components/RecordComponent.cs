using Microsoft.AspNetCore.Components;
using Stikling.Core;
using Stikling.Web.Services;

namespace Stikling.Web.Components;

/// <summary>
/// The base of every component, set in _Imports.razor. It hands an <see cref="UnreadableRecordException"/> to the
/// <see cref="RecordBoundary"/> around the page. Every other exception goes to the renderer as usual.
/// </summary>
/// <remarks>
/// Blazor's own error boundary can't do this. The renderer empties one for any exception before it asks what the
/// exception was, so a full database on Save would take the page and what was typed with it.
/// </remarks>
public abstract class RecordComponent : ComponentBase, IHandleEvent
{
    // True below something that already deals with the exception. A child's event is handled by its parent inside
    // the child's own handler, and the child must hear that it failed before it says anything was saved.
    private static readonly AsyncLocal<bool> handled = new();

    private bool started;
    private bool loaded;

    /// <summary>Null outside a page, where an unreadable record is like any other exception.</summary>
    [CascadingParameter]
    public RecordBoundary? Boundary { get; set; }

    public override Task SetParametersAsync(ParameterView parameters)
    {
        var first = !started;
        started = true;

        Task loading;
        var before = handled.Value;
        handled.Value = true;
        try
        {
            loading = base.SetParametersAsync(parameters);
        }
        finally
        {
            handled.Value = before;
        }

        if (loading.IsCompletedSuccessfully)
        {
            loaded |= first;
            return loading;
        }
        return Boundary is { } boundary ? WatchAsync(loading, first, boundary, boundary.Visit) : loading;
    }

    private async Task WatchAsync(Task loading, bool first, RecordBoundary boundary, int visit)
    {
        try
        {
            await loading;
            loaded |= first;
        }
        catch (UnreadableRecordException e)
        {
            boundary.LoadFailed(visit, e, pageIsEmpty: !loaded && GetType() == boundary.PageType);
        }
    }

    Task IHandleEvent.HandleEventAsync(EventCallbackWorkItem callback, object? arg) =>
        Boundary is { } boundary && !handled.Value
            ? HandleAsync(callback, arg, boundary)
            : RunAsync(callback, arg);

    private async Task HandleAsync(EventCallbackWorkItem callback, object? arg, RecordBoundary boundary)
    {
        // Goes back to what it was when this method returns
        handled.Value = true;
        boundary.Touch();
        var visit = boundary.Visit;
        var action = new RecordAction();
        try
        {
            await action.RunAsync(() => RunAsync(callback, arg));
        }
        catch (UnreadableRecordException e)
        {
            boundary.ActionFailed(visit, e, action.HasWrites);
            StateHasChanged();
        }
    }

    /// <summary>Runs a callback whose caller deals with an unreadable record itself.</summary>
    protected static async Task RunHandledAsync(Func<Task> action)
    {
        handled.Value = true;
        await action();
    }

    /// <summary>Only for a final refresh, when the caller can continue even if the page is stale.
    /// Keep writes outside this callback. An interrupted action can have saved only some of its changes.</summary>
    protected async Task ReloadAfterSaveAsync(Func<Task> reload)
    {
        if (Boundary is not { } boundary)
        {
            await reload();
            return;
        }

        var visit = boundary.Visit;
        try
        {
            await reload();
        }
        catch (UnreadableRecordException e)
        {
            boundary.AfterSaveFailed(visit, e);
        }
    }

    // The same as in ComponentBase, whose own can't be called from here
    private Task RunAsync(EventCallbackWorkItem callback, object? arg)
    {
        var task = callback.InvokeAsync(arg);
        var wait = task.Status is not (TaskStatus.RanToCompletion or TaskStatus.Canceled);
        StateHasChanged();
        return wait ? DrawAfterAsync(task) : Task.CompletedTask;
    }

    private async Task DrawAfterAsync(Task task)
    {
        try
        {
            await task;
        }
        catch
        {
            if (task.IsCanceled)
                return;
            throw;
        }
        StateHasChanged();
    }
}
