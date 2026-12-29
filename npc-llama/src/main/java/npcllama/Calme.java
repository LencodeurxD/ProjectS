package npcllama;

import java.util.EnumSet;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.phys.Vec3;

/**
 * Le corps au repos. Il ne décide de rien. Son regard vit comme celui d'un joueur qui bouge sa souris :
 * le décor la plupart du temps, un coup d'œil à l'autre de temps en temps, jamais un regard fixe.
 */
final class Calme extends Goal {
    private final NpcEntity pnj;
    private Vec3 vue;
    private boolean versLui;
    private int reste;

    Calme(NpcEntity pnj) {
        this.pnj = pnj;
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override public boolean canUse() { return pnj.veutRester(); }

    @Override public boolean canContinueToUse() { return pnj.veutRester(); }

    @Override public boolean requiresUpdateEveryTick() { return true; }

    @Override
    public void start() {
        pnj.getNavigation().stop();
        pnj.setSprinting(false);
        pnj.setPose(Pose.STANDING);
        vue = pnj.getEyePosition().add(pnj.getViewVector(1.0F).scale(16.0));
        versLui = false;
        reste = 0;
    }

    @Override
    public void tick() {
        ServerPlayer j = pnj.joueurProche();
        if (--reste <= 0) choisirRegard(j);
        Vec3 cible = versLui && j != null ? j.getEyePosition() : vue;
        pnj.getLookControl().setLookAt(cible.x, cible.y, cible.z, 16.0F, 14.0F);
    }

    private void choisirRegard(ServerPlayer j) {
        var hasard = pnj.getRandom();
        // En pleine conversation elle le regarde souvent ; sinon, rarement et brièvement
        versLui = j != null && !versLui && hasard.nextFloat() < (pnj.enConversation() ? 0.85F : 0.12F);
        if (versLui) {
            reste = pnj.enConversation() ? 30 + hasard.nextInt(40) : 14 + hasard.nextInt(16);
            return;
        }
        reste = 80 + hasard.nextInt(120);
        // Ailleurs que sur lui : petit mouvement près de ce qu'elle regardait déjà
        float base = pnj.getYHeadRot();
        float cap = (base + hasard.nextInt(51) - 25) * ((float) Math.PI / 180F);
        vue = pnj.getEyePosition().add(-Math.sin(cap) * 16, hasard.nextInt(9) - 3, Math.cos(cap) * 16);
    }
}
