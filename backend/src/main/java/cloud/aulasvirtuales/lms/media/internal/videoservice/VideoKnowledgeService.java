package cloud.aulasvirtuales.lms.media.internal.videoservice;

import cloud.aulasvirtuales.lms.media.VideoChunkHit;
import cloud.aulasvirtuales.lms.media.VideoKnowledge;
import cloud.aulasvirtuales.lms.media.VideoKnowledgeView;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Fachada pública del conocimiento de los vídeos ({@link VideoKnowledge}) sobre los almacenes de la ingesta y del indexado. */
@Service
@Transactional(readOnly = true)
public class VideoKnowledgeService implements VideoKnowledge {

    private final VideoKnowledgeStore knowledge;
    private final VideoChunkEmbeddingStore embeddings;

    public VideoKnowledgeService(VideoKnowledgeStore knowledge, VideoChunkEmbeddingStore embeddings) {
        this.knowledge = knowledge;
        this.embeddings = embeddings;
    }

    @Override
    public Optional<VideoKnowledgeView> knowledge(UUID videoId) {
        return knowledge.find(videoId).map(d -> new VideoKnowledgeView(videoId, d.arev(), d.language(), d.outputLanguage(), d.durationSec(),
                d.summary(), d.chapters(), d.concepts(), d.highlights(), d.questions(), d.transcript(), knowledge.hasMarkdown(videoId)));
    }

    @Override
    public Optional<String> markdown(UUID videoId) { return knowledge.markdown(videoId); }

    @Override
    public Set<UUID> withKnowledge(Collection<UUID> videoIds) { return knowledge.withKnowledge(videoIds); }

    @Override
    public boolean hasAnyChunkVectors(Collection<UUID> videoIds) { return embeddings.hasAnyVectors(videoIds); }

    @Override
    public boolean hasChunkVectors(Collection<UUID> videoIds, String modelId, int dimensions) {
        return embeddings.hasVectors(videoIds, modelId, dimensions);
    }

    @Override
    public List<VideoChunkHit> searchChunks(Collection<UUID> videoIds, String modelId, float[] query, int limit) {
        return embeddings.search(videoIds, modelId, query, limit).stream()
                .map(h -> new VideoChunkHit(h.videoId(), h.chunkId(), h.kind(), h.chapter(), h.startSec(), h.endSec(), h.snippet(), h.score()))
                .toList();
    }
}
