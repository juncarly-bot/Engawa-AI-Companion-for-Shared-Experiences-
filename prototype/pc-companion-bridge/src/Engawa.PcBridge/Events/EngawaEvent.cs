using System.Text.Json.Serialization;

namespace Engawa.PcBridge.Events;

/// <summary>
/// Wire envelope compatible with Stage-6 EVENT_SCHEMA.json (common-event-v1).
/// additionalProperties=false on the envelope: only the fields below may appear at top level.
/// Target-app / OCR / change details live inside attributes.
/// </summary>
public sealed class EngawaEvent
{
    [JsonPropertyName("event_id")] public string EventId { get; set; } = "";
    [JsonPropertyName("session_id")] public string SessionId { get; set; } = "";
    [JsonPropertyName("event_type")] public string EventType { get; set; } = "";
    [JsonPropertyName("media_ms")] public long MediaMs { get; set; }
    [JsonPropertyName("available_ms")] public long AvailableMs { get; set; }
    [JsonPropertyName("source")] public string Source { get; set; } = "";
    [JsonPropertyName("confidence")] public double Confidence { get; set; }
    [JsonPropertyName("entity_ids")] public List<string> EntityIds { get; set; } = new();
    [JsonPropertyName("attributes")] public Dictionary<string, object?> Attributes { get; set; } = new();
    [JsonPropertyName("evidence_ids")] public List<string> EvidenceIds { get; set; } = new();
    [JsonPropertyName("expires_at")] public long? ExpiresAt { get; set; }
    [JsonPropertyName("model_version")] public string ModelVersion { get; set; } = "";
    [JsonPropertyName("state")] public string State { get; set; } = "observed";
    [JsonPropertyName("supersedes_event_id")] public string? SupersedesEventId { get; set; }
    [JsonPropertyName("state_reason")] public string? StateReason { get; set; }
}

public static class EventTypes
{
    public const string ScreenChange = "screen_change";
    public const string SceneCut = "scene_cut";
    public const string AudioEvent = "audio_event";
    public const string GameState = "game_state";
    public const string HudValue = "hud_value";
    public const string GameEvent = "game_event";
    public const string ImportanceEvent = "importance_event";

    public static readonly HashSet<string> EventTypeEnum = new(StringComparer.Ordinal)
    {
        "scene_cut", "screen_change", "visual_object", "person_track", "person_reentry",
        "speech_segment", "speaker_turn", "audio_event", "audio_overlap", "asr_segment",
        "game_state", "hud_value", "game_event", "contradiction", "retraction",
        "memory_item", "memory_retrieval", "reaction_candidate", "importance_event",
    };

    public static readonly HashSet<string> SourceEnum = new(StringComparer.Ordinal)
    {
        "vad", "asr", "audio_model", "vision_model", "ocr", "tracker", "heuristic",
        "memory", "game_internal", "teacher_model", "user", "cloud_perception",
    };

    public static readonly HashSet<string> StateEnum = new(StringComparer.Ordinal)
    {
        "observed", "inferred", "uncertain", "retracted",
    };
}
