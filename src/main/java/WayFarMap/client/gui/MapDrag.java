package WayFarMap.client.gui;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.util.MathHelper;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import WayFarMap.Config;
import WayFarMap.client.Lang;
import WayFarMap.client.integration.ClaimsLayer;
import WayFarMap.client.map.ChunkLoadView;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.iso.IsoMap;

/** Rectangular chunk and claim selections, committed only on release. */
final class MapDrag {

    private final GuiWorldMap screen;

    MapDrag(GuiWorldMap screen) {
        this.screen = screen;
    }

    /** Chunks passed while dragging with Ctrl/Shift in the claims layer, applied on release. */
    final Set<Long> claimSelection = new LinkedHashSet<>();
    /** Most chunks a side of a claim drag takes. */
    private static final int CLAIM_MAX_SIDE = 64;
    private int claimButton = -1;
    int claimAction;
    /** Chunk where the drag started: the selection is the rectangle from it to the chunk under the mouse. */
    private int claimStartX, claimStartZ, claimEndX = Integer.MIN_VALUE, claimEndZ;

    // ---------------------------------------------------------------- chunk loading view

    /** Chunks picked by the drag going on in the area loading view. */
    final Set<Long> pickSelection = new LinkedHashSet<>();
    private int pickButton = -1;
    /**
     * What the drag going on does, set by the keys held when it started: Ctrl+LMB loads the chunks saved in the world,
     * Shift+LMB generates the chunks, Ctrl+Shift+LMB generates them with every cave layer, Ctrl+RMB deletes them from
     * the map, Shift+RMB takes them off the queue.
     */
    int pickMode = -1;
    static final int PICK_SAVED = 0, PICK_GENERATE = 1, PICK_GENERATE_CAVES = 2, PICK_DELETE = 3, PICK_CANCEL = 4;
    int pickStartX, pickStartZ, pickEndX = Integer.MIN_VALUE, pickEndZ;

    /**
     * A drag with Ctrl or Shift picks a rectangle of chunks; what it does depends on the button and the keys held when
     * it starts (see {@link #pickMode}).
     */
    boolean startPick(int mouseX, int mouseY, int button) {
        boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        boolean shift = isShiftDown();
        if (button == 0) {
            pickMode = ctrl && shift ? PICK_GENERATE_CAVES : ctrl ? PICK_SAVED : shift ? PICK_GENERATE : -1;
        } else {
            pickMode = ctrl ? PICK_DELETE : shift ? PICK_CANCEL : -1;
        }
        if (pickMode < 0) {
            return false;
        }
        pickButton = button;
        pickStartX = MathHelper
            .floor_double(screen.camera.centerX + (mouseX - screen.width / 2.0) / screen.camera.scale) >> 4;
        pickStartZ = MathHelper
            .floor_double(screen.camera.centerZ + (mouseY - screen.height / 2.0) / screen.camera.scale) >> 4;
        pickEndX = Integer.MIN_VALUE;
        updatePickRectangle(pickStartX, pickStartZ);
        return true;
    }

    void updatePick(int mouseX, int mouseY) {
        if (pickButton < 0) {
            return;
        }
        if (!Mouse.isButtonDown(pickButton)) {
            finishPick();
            return;
        }
        updatePickRectangle(
            MathHelper.floor_double(screen.camera.centerX + (mouseX - screen.width / 2.0) / screen.camera.scale) >> 4,
            MathHelper.floor_double(screen.camera.centerZ + (mouseY - screen.height / 2.0) / screen.camera.scale) >> 4);
    }

    private void updatePickRectangle(int endX, int endZ) {
        if (endX == pickEndX && endZ == pickEndZ) {
            return;
        }
        pickEndX = endX;
        pickEndZ = endZ;
        pickSelection.clear();
        pickSelection.addAll(ChunkLoadView.rectangle(pickStartX, pickStartZ, endX, endZ));
    }

    /**
     * The drag ends and does its work at once: loads, deletes from the map (both for the 3D map too while blocks are
     * recorded) or takes the chunks off the queue.
     */
    private void finishPick() {
        if (pickButton < 0) {
            return;
        }
        pickButton = -1;
        int dimension = screen.client().theWorld.provider.dimensionId;
        int mode = pickMode;
        pickMode = -1;
        switch (mode) {
            case PICK_SAVED:
                ChunkLoadView.pick(dimension, pickSelection, false, true, false);
                break;
            case PICK_GENERATE:
                ChunkLoadView.pick(dimension, pickSelection, false, false, false);
                break;
            case PICK_GENERATE_CAVES:
                ChunkLoadView.pick(dimension, pickSelection, false, false, true);
                break;
            case PICK_CANCEL:
                if (ChunkLoadView.anyPending(dimension, pickSelection)) {
                    ChunkLoadView.pick(dimension, pickSelection, true, true, false);
                }
                break;
            case PICK_DELETE:
                if (ChunkLoadView.anyPending(dimension, pickSelection)) {
                    ChunkLoadView.pick(dimension, pickSelection, true, true, false);
                }
                if (ChunkLoadView.countOnMap(MapManager.INSTANCE.getViewMap(), pickSelection) > 0) {
                    deleteChunks(dimension, new ArrayList<>(pickSelection), Config.chunkload3d);
                }
                break;
            default:
                break;
        }
        pickSelection.clear();
    }

    private void deleteChunks(int dimension, List<Long> chunks, boolean with3d) {
        int deleted = MapManager.INSTANCE.deleteFlatChunks(dimension, chunks);
        if (with3d) {
            IsoMap.INSTANCE.deleteChunks(dimension, chunks);
        }
        ChunkLoadView.refresh();
        screen.client().thePlayer.addChatMessage(
            Lang.chat(with3d ? "wayfarmap.chunkload.deleted_3d" : "wayfarmap.chunkload.deleted_2d", deleted));
    }

    private static boolean isShiftDown() {
        return Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
    }

    /**
     * With Ctrl and/or Shift held, a drag selects the rectangle of chunks between where it started and the mouse
     * instead of moving the map. Left button: Ctrl claims, Shift chunk loads own claims, both claim and load. Right
     * button: Ctrl unclaims, Shift unloads, both unload and unclaim.
     */
    boolean startClaimPaint(int mouseX, int mouseY, int button) {
        boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        boolean shift = Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
        if (!ctrl && !shift) {
            return false;
        }
        if (button == 0) {
            claimAction = ctrl && shift ? ClaimsLayer.CLAIM_AND_LOAD : ctrl ? ClaimsLayer.CLAIM : ClaimsLayer.LOAD;
        } else {
            claimAction = ctrl && shift ? ClaimsLayer.UNLOAD_AND_UNCLAIM
                : ctrl ? ClaimsLayer.UNCLAIM : ClaimsLayer.UNLOAD;
        }
        claimButton = button;
        claimStartX = MathHelper
            .floor_double(screen.camera.centerX + (mouseX - screen.width / 2.0) / screen.camera.scale) >> 4;
        claimStartZ = MathHelper
            .floor_double(screen.camera.centerZ + (mouseY - screen.height / 2.0) / screen.camera.scale) >> 4;
        claimEndX = Integer.MIN_VALUE;
        updateClaimRectangle(claimStartX, claimStartZ);
        return true;
    }

    /** Called every frame: adds the chunks under the mouse, and finishes when the button was released. */
    void updateClaimPaint(int mouseX, int mouseY) {
        if (claimButton < 0) {
            return;
        }
        if (!Mouse.isButtonDown(claimButton)) {
            finishClaimPaint();
            return;
        }
        int chunkX = MathHelper
            .floor_double(screen.camera.centerX + (mouseX - screen.width / 2.0) / screen.camera.scale) >> 4;
        int chunkZ = MathHelper
            .floor_double(screen.camera.centerZ + (mouseY - screen.height / 2.0) / screen.camera.scale) >> 4;
        updateClaimRectangle(chunkX, chunkZ);
    }

    /** Selects every fitting chunk in the rectangle from the start chunk to the given one. */
    private void updateClaimRectangle(int endX, int endZ) {
        if (endX == claimEndX && endZ == claimEndZ) {
            return;
        }
        claimEndX = endX;
        claimEndZ = endZ;
        claimSelection.clear();
        int dimension = screen.client().theWorld.provider.dimensionId;
        // Capped so a huge accidental drag can't send thousands of chunks: from the start, whichever way it goes.
        int limitX = ChunkLoadView.clampEnd(claimStartX, endX, CLAIM_MAX_SIDE);
        int limitZ = ChunkLoadView.clampEnd(claimStartZ, endZ, CLAIM_MAX_SIDE);
        int minX = Math.min(claimStartX, limitX), maxX = Math.max(claimStartX, limitX);
        int minZ = Math.min(claimStartZ, limitZ), maxZ = Math.max(claimStartZ, limitZ);
        for (int chunkX = minX; chunkX <= maxX; chunkX++) {
            for (int chunkZ = minZ; chunkZ <= maxZ; chunkZ++) {
                if (ClaimsLayer.accepts(claimAction, chunkX, chunkZ, dimension)) {
                    claimSelection.add(ClaimsLayer.pack(chunkX, chunkZ));
                }
            }
        }
    }

    private void finishClaimPaint() {
        if (claimButton < 0) {
            return;
        }
        claimButton = -1;
        ClaimsLayer.apply(claimAction, new ArrayList<>(claimSelection));
        claimSelection.clear();
    }

    /** A covered map has no valid mouse position. Do not finish either selection on release. */
    void cancelDrags() {
        screen.camera.dragging = false;
        screen.cancelSliders();
        cancelPick();
        cancelClaim();
    }

    boolean picking() {
        return pickButton >= 0;
    }

    boolean claiming() {
        return claimButton >= 0;
    }

    boolean cancelPick() {
        boolean active = picking();
        pickButton = -1;
        pickMode = -1;
        pickSelection.clear();
        return active;
    }

    void cancelClaim() {
        claimButton = -1;
        claimSelection.clear();
    }

    void release(int button) {
        if (button == claimButton) {
            finishClaimPaint();
        }
        if (button == pickButton) {
            finishPick();
        }
    }
}
