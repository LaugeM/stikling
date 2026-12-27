using System.Collections;
using System.Reflection;
using System.Runtime.CompilerServices;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace Stikling.Web.Services;

/// <summary>
/// Makes copies of records that share nothing that can be changed with the original, so a page can edit what it
/// was given without anyone else seeing it. Every field is copied, also the ones this version of the app
/// doesn't know (<c>ExtensionData</c>) and any field added later. A type with something in it that isn't known to
/// be safe to share, and that this can't copy, has no copier.
/// </summary>
public static class RecordCopier
{
    private static readonly Dictionary<Type, Func<object, object>?> Copiers = [];

    private static readonly Func<object, object> Shallow = typeof(object)
        .GetMethod(nameof(MemberwiseClone), BindingFlags.Instance | BindingFlags.NonPublic)!
        .CreateDelegate<Func<object, object>>();

    /// <summary>The copier for a type, or null when it can't be copied safely.</summary>
    public static Func<object, object>? For(Type type) => CopierOf(type);

    private static Func<object, object>? CopierOf(Type type)
    {
        if (Copiers.TryGetValue(type, out var known))
            return known;

        // A type that holds itself finds this null and isn't copied
        Copiers[type] = null;
        return Copiers[type] = Build(type);
    }

    private static Func<object, object>? Build(Type type)
    {
        if (type.IsGenericType && type.GetGenericTypeDefinition() == typeof(List<>))
            return Generic(nameof(ListCopier), type);
        if (type.IsGenericType && type.GetGenericTypeDefinition() == typeof(Dictionary<,>))
            return IsShareable(type.GetGenericArguments()[0]) ? Generic(nameof(DictionaryCopier), type) : null;
        return IsPlainClass(type) ? ObjectCopier(type) : null;
    }

    // Only the app's own classes, whose instances are always of exactly the declared type when they come from storage
    private static bool IsPlainClass(Type type) =>
        type is { IsClass: true, IsAbstract: false, IsArray: false }
        && type.Assembly.GetName().Name!.StartsWith("Stikling.", StringComparison.Ordinal)
        && !typeof(IEnumerable).IsAssignableFrom(type)
        && !typeof(Delegate).IsAssignableFrom(type)
        && !type.IsDefined(typeof(JsonPolymorphicAttribute))
        && !type.IsDefined(typeof(JsonDerivedTypeAttribute));

    private static Func<object, object>? Generic(string name, Type type) =>
        (Func<object, object>?)typeof(RecordCopier)
            .GetMethod(name, BindingFlags.Static | BindingFlags.NonPublic)!
            .MakeGenericMethod(type.GetGenericArguments())
            .Invoke(null, null);

    private static Func<object, object>? ListCopier<T>()
    {
        if (IsShareable(typeof(T)))
            return list => new List<T>((List<T>)list);
        if (CopierOf(typeof(T)) is not { } copy)
            return null;
        return list =>
        {
            var from = (List<T>)list;
            var to = new List<T>(from.Count);
            foreach (var item in from)
                to.Add(item is null ? item : (T)copy(item));
            return to;
        };
    }

    private static Func<object, object>? DictionaryCopier<TKey, TValue>() where TKey : notnull
    {
        if (IsShareable(typeof(TValue)))
            return map => new Dictionary<TKey, TValue>((Dictionary<TKey, TValue>)map, ((Dictionary<TKey, TValue>)map).Comparer);
        if (CopierOf(typeof(TValue)) is not { } copy)
            return null;
        return map =>
        {
            var from = (Dictionary<TKey, TValue>)map;
            var to = new Dictionary<TKey, TValue>(from.Count, from.Comparer);
            foreach (var (key, value) in from)
                to.Add(key, value is null ? value : (TValue)copy(value));
            return to;
        };
    }

    private static Func<object, object>? ObjectCopier(Type type)
    {
        var parts = new List<Action<object>>();
        foreach (var field in FieldsOf(type))
        {
            if (IsShareable(field.FieldType))
                continue;
            if (CopierOf(field.FieldType) is not { } copy)
                return null;
            parts.Add(PartCopier(type, field, copy));
        }

        if (parts.Count == 0)
            return Shallow;
        var copyParts = parts.ToArray();
        return value =>
        {
            var made = Shallow(value);
            foreach (var copyPart in copyParts)
                copyPart(made);
            return made;
        };
    }

    // Through the property where there is one that only gets and sets the field, which is much faster than through the field
    private static Action<object> PartCopier(Type type, FieldInfo field, Func<object, object> copy)
    {
        if (field.IsDefined(typeof(CompilerGeneratedAttribute))
            && field.Name.StartsWith('<') && field.Name.IndexOf('>') is > 1 and var end
            && field.DeclaringType!.GetProperty(field.Name[1..end], BindingFlags.Instance | BindingFlags.Public | BindingFlags.DeclaredOnly)
                is { GetMethod: { } get, SetMethod: { } set } property
            && property.PropertyType == field.FieldType)
        {
            return (Action<object>)typeof(RecordCopier)
                .GetMethod(nameof(PropertyCopier), BindingFlags.Static | BindingFlags.NonPublic)!
                .MakeGenericMethod(field.DeclaringType!, field.FieldType)
                .Invoke(null, [get, set, copy])!;
        }

        return made =>
        {
            if (field.GetValue(made) is { } value)
                field.SetValue(made, copy(value));
        };
    }

    private static Action<object> PropertyCopier<TOwner, TValue>(MethodInfo getter, MethodInfo setter, Func<object, object> copy)
        where TOwner : class
        where TValue : class
    {
        var get = getter.CreateDelegate<Func<TOwner, TValue?>>();
        var set = setter.CreateDelegate<Action<TOwner, TValue>>();
        return made =>
        {
            var owner = (TOwner)made;
            if (get(owner) is { } value)
                set(owner, (TValue)copy(value));
        };
    }

    private static IEnumerable<FieldInfo> FieldsOf(Type type)
    {
        for (var t = type; t is not null && t != typeof(object); t = t.BaseType)
        {
            foreach (var field in t.GetFields(
                BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.DeclaredOnly))
                yield return field;
        }
    }

    // Never changes once made, so the copy and the original can hold the same one
    private static bool IsShareable(Type type)
    {
        if (type == typeof(string) || type.IsPrimitive || type.IsEnum)
            return true;
        if (type == typeof(decimal) || type == typeof(Guid) || type == typeof(DateOnly) || type == typeof(TimeOnly)
            || type == typeof(DateTime) || type == typeof(DateTimeOffset) || type == typeof(TimeSpan) || type == typeof(JsonElement))
            return true;
        if (Nullable.GetUnderlyingType(type) is { } inner)
            return IsShareable(inner);
        return type.IsValueType
            && type.Assembly.GetName().Name!.StartsWith("Stikling.", StringComparison.Ordinal)
            && FieldsOf(type).All(f => IsShareable(f.FieldType));
    }
}
