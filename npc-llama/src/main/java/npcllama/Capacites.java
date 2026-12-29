package npcllama;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Des choses que son corps SAIT faire. Aucune ne se déclenche seule : c'est son esprit qui choisit.
 */
final class Capacites {
    private Capacites() { }

    /** Marcher en rond autour de quelqu'un en le regardant. */
    static final class Tourner extends Goal {
        private final NpcEntity pnj;
        private ServerPlayer autour;
        private long fin;
        private int recalcul;
        private int sens = 1;

        Tourner(NpcEntity pnj) {
            this.pnj = pnj;
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        void commencer(ServerPlayer j, int secondes) {
            autour = j;
            fin = System.currentTimeMillis() + secondes * 1000L;
            sens = pnj.getRandom().nextBoolean() ? 1 : -1;
            recalcul = 0;
        }

        void arreter() { autour = null; }

        boolean actif() {
            return autour != null && autour.isAlive() && autour.level() == pnj.level()
                    && System.currentTimeMillis() < fin && pnj.distanceToSqr(autour) < 20 * 20;
        }

        @Override public boolean canUse() { return actif(); }
        @Override public boolean canContinueToUse() { return actif(); }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override
        public void tick() {
            pnj.getLookControl().setLookAt(autour.getX(), autour.getEyeY(), autour.getZ(), 30.0F, 20.0F);
            if (--recalcul > 0 && !pnj.getNavigation().isDone()) return;
            recalcul = 8;
            double angle = Math.atan2(pnj.getZ() - autour.getZ(), pnj.getX() - autour.getX()) + sens * 0.9;
            pnj.getNavigation().moveTo(autour.getX() + Math.cos(angle) * 3.0, autour.getY(),
                    autour.getZ() + Math.sin(angle) * 3.0, 1.0);
        }

        @Override public void stop() { pnj.getNavigation().stop(); }
    }

    /** Comparer le terrain autour d'elle, puis aller voir sur place le meilleur endroit. */
    static final class Prospecter extends Goal {
        private final NpcEntity pnj;
        private boolean demande;
        private boolean choisi;
        private BlockPos but;
        private String atouts = "";
        private int duree;
        private int sansProgres;
        private double meilleure;

        Prospecter(NpcEntity pnj) {
            this.pnj = pnj;
            setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
        }

        void commencer() {
            demande = true;
            choisi = false;
        }

        void arreter() {
            demande = false;
            but = null;
        }

        boolean actif() { return demande; }

        @Override public boolean canUse() { return demande; }
        @Override public boolean canContinueToUse() { return demande; }
        @Override public boolean requiresUpdateEveryTick() { return true; }


        @Override
        public void tick() {
            if (!choisi) {
                choisi = true;
                but = choisir();
                duree = 0;
                sansProgres = 0;
                meilleure = Double.MAX_VALUE;
                pnj.getNavigation().stop();
                pnj.getNavigation().setMaxVisitedNodesMultiplier(4.0F);
            }
            if (but == null) {
                finir("Tu as comparé le terrain autour et rien ne te plaît : aucun coin assez plat et sec.");
                return;
            }
            double dx = but.getX() + 0.5 - pnj.getX();
            double dz = but.getZ() + 0.5 - pnj.getZ();
            double d = Math.sqrt(dx * dx + dz * dz);
            if (d <= 3.0) {
                pnj.dernierEndroit = but;
                finir("Tu es arrivée à un endroit que tu as repéré : " + atouts + ". Pour y emmener quelqu'un : "
                        + "va d'abord le voir (venir), puis montrer avec la cible \"endroit\".");
                return;
            }
            if (d < meilleure - 1.0) {
                meilleure = d;
                sansProgres = 0;
            }
            if (++duree > 1200 || ++sansProgres > 200) {
                finir("Tu avais repéré un endroit (" + atouts + ") mais tu n'arrives pas à t'y rendre.");
                return;
            }
            pnj.getLookControl().setLookAt(but.getX() + 0.5, pnj.getEyeY(), but.getZ() + 0.5, 20.0F, 18.0F);
            if (duree % 30 == 1 || pnj.getNavigation().isDone()) {
                pnj.getNavigation().moveTo(but.getX() + 0.5, but.getY(), but.getZ() + 0.5, 1.0);
            }
        }

        private void finir(String constat) {
            arreter();
            pnj.getNavigation().stop();
            pnj.esprit.evenement(constat, true);
        }

        private static int hauteur(Level monde, Heightmap.Types type, int x, int z) {
            return monde.getHeight(type, x, z);
        }

        private static boolean eau(Level monde, int x, int z) {
            if (!monde.hasChunk(x >> 4, z >> 4)) return false;
            int y = hauteur(monde, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            return !monde.getFluidState(new BlockPos(x, y - 1, z)).isEmpty();
        }

        /** Note chaque point déjà chargé autour d'elle : plat, sec, eau et arbres proches, hauteur. */
        private BlockPos choisir() {
            Level monde = pnj.level();
            BlockPos moi = pnj.blockPosition();
            BlockPos choix = null;
            double record = -1000;
            for (int dx = -48; dx <= 48; dx += 6) {
                for (int dz = -48; dz <= 48; dz += 6) {
                    int x = moi.getX() + dx;
                    int z = moi.getZ() + dz;
                    double loin = Math.sqrt(dx * dx + dz * dz);
                    if (loin < 12 || !monde.hasChunk(x >> 4, z >> 4)) continue;
                    int y = hauteur(monde, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos p = new BlockPos(x, y, z);
                    if (!pnj.solSur(p)) continue;

                    int plats = 0;
                    for (int ax = -4; ax <= 4; ax += 2) {
                        for (int az = -4; az <= 4; az += 2) {
                            int h = hauteur(monde, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x + ax, z + az);
                            if (Math.abs(h - y) <= 1 && !eau(monde, x + ax, z + az)) plats++;
                        }
                    }
                    if (plats < 18) continue; // sur 25 points

                    boolean presEau = false;
                    int arbres = 0;
                    int autourSomme = 0;
                    for (int i = 0; i < 8; i++) {
                        double a = i * Math.PI / 4;
                        for (int r = 8; r <= 16; r += 4) {
                            int ex = x + (int) Math.round(Math.cos(a) * r);
                            int ez = z + (int) Math.round(Math.sin(a) * r);
                            if (eau(monde, ex, ez)) presEau = true;
                            if (hauteur(monde, Heightmap.Types.MOTION_BLOCKING, ex, ez)
                                    > hauteur(monde, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, ex, ez)) arbres++;
                        }
                        autourSomme += hauteur(monde, Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                                x + (int) Math.round(Math.cos(a) * 24), z + (int) Math.round(Math.sin(a) * 24));
                    }
                    double domine = Math.max(0, Math.min(2.0, (y - autourSomme / 8.0) / 4.0));
                    double note = plats / 5.0 + (presEau ? 2.0 : 0) + Math.min(arbres, 6) * 0.4 + domine - loin / 48.0;
                    if (note > record) {
                        record = note;
                        choix = p;
                        List<String> faits = new ArrayList<>();
                        faits.add("terrain plat et sec");
                        if (presEau) faits.add("de l'eau tout près");
                        if (arbres > 0) faits.add("des arbres à côté");
                        if (domine >= 1) faits.add("en hauteur, avec une vue");
                        atouts = String.join(", ", faits);
                    }
                }
            }
            return choix;
        }
    }
}
