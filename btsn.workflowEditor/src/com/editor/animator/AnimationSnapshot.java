package com.editor.animator;

import java.util.List;
import java.util.Map;

/**
 * Animation snapshot at a point in time.
 * Extracted from TokenAnimator - NO LOGIC CHANGES.
 */
public class AnimationSnapshot {
    public final Map<String, TokenAnimState> tokenStates;
    public final Map<String, List<BufferedToken>> bufferStates;
    public final Map<String, Integer> discardedCounts;
    public final Map<String, Integer> refusalCounts;
    
    public AnimationSnapshot(Map<String, TokenAnimState> tokenStates,
                            Map<String, List<BufferedToken>> bufferStates) {
        this(tokenStates, bufferStates, java.util.Collections.emptyMap());
    }

    public AnimationSnapshot(Map<String, TokenAnimState> tokenStates,
                            Map<String, List<BufferedToken>> bufferStates,
                            Map<String, Integer> discardedCounts) {
        this(tokenStates, bufferStates, discardedCounts, java.util.Collections.emptyMap());
    }

    public AnimationSnapshot(Map<String, TokenAnimState> tokenStates,
                            Map<String, List<BufferedToken>> bufferStates,
                            Map<String, Integer> discardedCounts,
                            Map<String, Integer> refusalCounts) {
        this.tokenStates = tokenStates;
        this.bufferStates = bufferStates;
        this.discardedCounts = discardedCounts;
        this.refusalCounts = refusalCounts;
    }
}
