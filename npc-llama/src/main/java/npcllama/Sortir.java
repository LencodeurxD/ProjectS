package npcllama;

import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Tombée dans un trou, elle fait comme une joueuse : elle se taille un escalier et remonte, sans rien demander.
 * Elle ne casse que du terrain naturel.
 */
final class Sortir extends Goal {
    private static final int PETIT = 40; // moins de cases atteignables que ça, sans vide autour : c'est un trou

    private final NpcEntity pnj;
    private Direction cote;
    private BlockPos marche;
    private int travail;
    private int duree;
    private int prochainExamen;

    Sortir(NpcEntity pnj) {
        this.pnj = pnj;
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK, Goal.Flag.JUMP));
    }

    private boolean libre(BlockPos p) {
        BlockState e = pnj.level().getBlockState(p);
        return e.getCollisionShape(pnj.level(), p).isEmpty() && e.getFluidState().isEmpty();
    }

    private boolean solide(BlockPos p) {
        return !pnj.level().getBlockState(p).getCollisionShape(pnj.level(), p).isEmpty();
    }

    /** Parcourt ce qu'elle peut atteindre à pied : marcher, monter d'un bloc, descendre de trois au plus. */
    private boolean dansUnTrou() {
        BlockPos depart = pnj.blockPosition();
        ArrayDeque<BlockPos> aVoir = new ArrayDeque<>();
        Set<BlockPos> vus = new HashSet<>();
        aVoir.add(depart);
        vus.add(depart);
        while (!aVoir.isEmpty()) {
            BlockPos p = aVoir.poll();
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos f = p.relative(d);
                BlockPos suite = null;
                if (libre(f) && libre(f.above())) {
                    int chute = 0;
                    while (chute <= 3 && libre(f.below(chute + 1))) chute++;
                    if (chute > 3 || !pnj.level().getFluidState(f.below(chute + 1)).isEmpty()) return false;
                    suite = f.below(chute);
                } else if (solide(f) && libre(f.above()) && libre(f.above(2)) && libre(p.above(2))) {
                    suite = f.above();
                } else if (!pnj.level().getFluidState(f).isEmpty()) {
                    return false;
                }
                if (suite != null && vus.add(suite)) {
                    if (vus.size() >= PETIT) return false;
                    aVoir.add(suite);
                }
            }
        }
        return true;
    }

    private boolean naturel(BlockPos p) {
        BlockState e = pnj.level().getBlockState(p);
        return e.is(BlockTags.DIRT) || e.is(BlockTags.BASE_STONE_OVERWORLD) || e.is(BlockTags.SAND)
                || e.is(BlockTags.LEAVES) || e.is(BlockTags.SNOW) || e.is(BlockTags.TERRACOTTA)
                || e.is(Blocks.GRAVEL) || e.is(Blocks.SANDSTONE) || e.is(Blocks.CLAY);
    }

    private boolean degageable(BlockPos p) {
        return libre(p) || naturel(p);
    }

    /** La prochaine marche possible : un bloc solide à côté, avec de quoi dégager la place au-dessus. */
    private boolean choisirMarche() {
        BlockPos moi = pnj.blockPosition();
        for (int recul = 0; recul <= 6; recul++) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                if (cote != null && recul == 0 && d != cote) continue; // garde la même direction si possible
                BlockPos f = moi.relative(d, Math.max(1, recul));
                if (solide(f) && degageable(f.above()) && degageable(f.above(2)) && degageable(moi.above(2))) {
                    cote = d;
                    marche = f;
                    return true;
                }
            }
        }
        cote = null;
        return false;
    }

    @Override
    public boolean canUse() {
        if (!pnj.estFemme() || !pnj.onGround() || pnj.isInWater() || pnj.tickCount < prochainExamen) return false;
        prochainExamen = pnj.tickCount + 40;
        if (!pnj.level().getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) return false;
        cote = null;
        return dansUnTrou() && choisirMarche();
    }

    @Override public boolean canContinueToUse() { return marche != null && duree < 20 * 60; }

    @Override public boolean requiresUpdateEveryTick() { return true; }

    @Override
    public void start() {
        duree = 0;
        travail = 0;
        pnj.getNavigation().stop();
        pnj.noterActivite("se taille un escalier pour sortir d'un trou");
        NpcLlama.LOG.info("[trou] elle remonte en {}", pnj.blockPosition().toShortString());
    }

    @Override
    public void tick() {
        duree++;
        ServerLevel monde = (ServerLevel) pnj.level();
        BlockPos moi = pnj.blockPosition();
        if (moi.getY() > marche.getY()) { // marche gravie
            marche = dansUnTrou() && choisirMarche() ? marche : null;
            return;
        }
        // S'approcher du mur choisi
        double dx = marche.getX() + 0.5 - pnj.getX(), dz = marche.getZ() + 0.5 - pnj.getZ();
        if (dx * dx + dz * dz > 1.8 * 1.8) {
            pnj.getMoveControl().setWantedPosition(marche.getX() + 0.5 - cote.getStepX(), pnj.getY(),
                    marche.getZ() + 0.5 - cote.getStepZ(), 1.0);
            return;
        }
        for (BlockPos p : new BlockPos[]{moi.above(2), marche.above(2), marche.above()}) {
            if (libre(p)) continue;
            if (!naturel(p)) {
                marche = choisirMarche() ? marche : null;
                return;
            }
            pnj.getLookControl().setLookAt(p.getX() + 0.5, p.getY() + 0.5, p.getZ() + 0.5);
            if (travail % 5 == 0) pnj.swing(InteractionHand.MAIN_HAND);
            float durete = monde.getBlockState(p).getDestroySpeed(monde, p);
            if (++travail >= Math.max(6, (int) (durete * 20))) {
                monde.destroyBlock(p, true);
                travail = 0;
            }
            return;
        }
        pnj.getMoveControl().setWantedPosition(marche.getX() + 0.5, marche.getY() + 1, marche.getZ() + 0.5, 1.0);
        if (pnj.onGround()) pnj.getJumpControl().jump();
    }

    @Override
    public void stop() {
        marche = null;
        prochainExamen = pnj.tickCount + 60;
    }
}
