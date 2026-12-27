using System.Globalization;
using System.Reflection;
using System.Runtime.CompilerServices;
using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Timeline;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>Runs the tests with English text, so they pass on a computer set to another language too.</summary>
internal static class EnglishText
{
    [ModuleInitializer]
    internal static void Use()
    {
        var english = CultureInfo.GetCultureInfo("en-GB");
        CultureInfo.DefaultThreadCurrentUICulture = english;
        CultureInfo.DefaultThreadCurrentCulture = english;
        CultureInfo.CurrentUICulture = english;
        CultureInfo.CurrentCulture = english;
    }
}

/// <summary>
/// Gives what a test waits for longer than the one second bUnit does. The tests run side by side, and a busy build
/// machine can take longer than that before it looks the first time. A test that passes doesn't get slower.
/// </summary>
internal static class LongerWaits
{
    [ModuleInitializer]
    internal static void Use() => BunitContext.DefaultWaitTimeout = TimeSpan.FromSeconds(15);
}

/// <summary>An implementation of any interface that answers every call with nothing: an empty list, null or a default.</summary>
public class EmptyRepository : DispatchProxy
{
    public static T Of<T>() where T : class => Create<T, EmptyRepository>();

    protected override object? Invoke(MethodInfo? targetMethod, object?[]? args)
    {
        var type = targetMethod!.ReturnType;
        if (type == typeof(Task))
            return Task.CompletedTask;
        if (type == typeof(ValueTask))
            return default(ValueTask);
        if (type.IsGenericType && type.GetGenericTypeDefinition() == typeof(Task<>))
        {
            var inner = type.GetGenericArguments()[0];
            return typeof(Task).GetMethod(nameof(Task.FromResult))!.MakeGenericMethod(inner).Invoke(null, [EmptyOf(inner)]);
        }
        return EmptyOf(type);
    }

    private static object? EmptyOf(Type type)
    {
        if (type.IsGenericType)
        {
            var generic = type.GetGenericTypeDefinition();
            var arguments = type.GetGenericArguments();
            if (arguments.Length == 1 && generic == typeof(List<>))
                return Activator.CreateInstance(type);
            if (arguments.Length == 1 && (generic == typeof(IReadOnlyList<>) || generic == typeof(IEnumerable<>) || generic == typeof(IReadOnlyCollection<>)))
                return Array.CreateInstance(arguments[0], 0);
            if (generic == typeof(IReadOnlySet<>))
                return Activator.CreateInstance(typeof(HashSet<>).MakeGenericType(arguments));
            if (generic == typeof(IReadOnlyDictionary<,>) || generic == typeof(Dictionary<,>) || generic == typeof(IDictionary<,>))
                return Activator.CreateInstance(typeof(Dictionary<,>).MakeGenericType(arguments));
        }
        return type.IsValueType ? Activator.CreateInstance(type) : null;
    }
}

/// <summary>
/// A repository that works like the one given until <see cref="Error"/> is set. After that every call fails a
/// moment later, the way a read of the browser's database does.
/// </summary>
public class FailingRepository : DispatchProxy
{
    private object? inner;

    public Exception? Error { get; set; }

    /// <summary>What has been called, in order.</summary>
    public List<string> Calls { get; } = [];

    /// <summary>What a call waits for before it fails.</summary>
    public Task After { get; set; } = Task.CompletedTask;

    public static T Of<T>(Exception error, Task? after = null) where T : class
    {
        var made = Over<T>(null, out var control);
        control.Error = error;
        control.After = after ?? Task.CompletedTask;
        return made;
    }

    public static T Over<T>(T? inner, out FailingRepository control) where T : class
    {
        var made = Create<T, FailingRepository>();
        control = (FailingRepository)(object)made;
        control.inner = inner;
        return made;
    }

    protected override object? Invoke(MethodInfo? targetMethod, object?[]? args)
    {
        Calls.Add(targetMethod!.Name);
        if (Error is null)
            return targetMethod.Invoke(inner, args);
        var type = targetMethod.ReturnType;
        var result = type.IsGenericType ? type.GetGenericArguments()[0] : typeof(object);
        return typeof(FailingRepository).GetMethod(nameof(FailAsync), BindingFlags.NonPublic | BindingFlags.Static)!
            .MakeGenericMethod(result).Invoke(null, [Error, After]);
    }

    private static async Task<T> FailAsync<T>(Exception error, Task after)
    {
        await Task.Yield();
        await after;
        throw error;
    }
}

internal static class TestServices
{
    /// <summary>What the components that show a plant's tile need: the time and the covers, with no photos stored.</summary>
    public static void AddTileServices(this BunitContext context)
    {
        context.Services.AddSingleton(TimeProvider.System);
        context.Services.AddSingleton(EmptyRepository.Of<IPhotoRepository>());
        context.Services.AddScoped<CoverPhotos>();
    }
}
