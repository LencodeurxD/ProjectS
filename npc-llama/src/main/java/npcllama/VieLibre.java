package npcllama;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * La vie de Femme quand personne ne lui demande rien.
 * Chaque envie a une raison réelle dans le monde, une durée, et une fin.
 * Le choix est tiré au sort selon la situation, sans répéter les dernières envies.
 * Si le joueur fait quelque chose de nouveau, elle change d'idée après un petit temps de réaction.
 */
final class VieLibre extends Goal {
    private enum Envie { RATTRAPER, DEVANCER, VOIR_TRAVAIL, ANIMAL, FLEUR, EAU, HAUTEUR, DANS_LE_DOS, FLANER }

    private final NpcEntity pnj;
    private final Deque<Envie> dernieres = new ArrayDeque<>();
    private Envie envie;
    private ServerPlayer joueur;
    private BlockPos lieu;          // destination
    private Vec3 regard;            // point regardé une fois sur place
    private Animal animal;
    private int duree;              // ticks restants
    private int surPlace;           // ticks passés arrivée
    private int prochainPas;        // prochain petit déplacement une fois sur place
    private int reaction = -1;      // ticks avant de changer d'idée
    private Envie prochaine;        // idée provoquée par le joueur
    private Vec3 joueurAvant = Vec3.ZERO;
    private Vec3 marcheJoueur = Vec3.ZERO;
    private boolean joueurTravaillait;
    private int derniereMesure;

    VieLibre(NpcEntity pnj) {
        this.pnj = pnj;
        setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override public boolean requiresUpdateEveryTick() { return true; }

    @Override
    public boolean canUse() {
        Player p = pnj.level().getNearestPlayer(pnj, -1.0);
        if (!(p instanceof ServerPlayer sp) || sp.isSpectator() || !pnj.libreDeVivre(sp)) return false;
        suivreJoueur(sp);
        joueur = sp;
        return choisir(prochaine);
    }

    @Override
    public boolean canContinueToUse() {
        return envie != null && duree > 0 && joueur != null && joueur.isAlive()
                && joueur.level() == pnj.level() && pnj.libreDeVivre(joueur);
    }

    @Override
    public void stop() {
        if (envie != null) {
            dernieres.addLast(envie);
            while (dernieres.size() > 3) dernieres.removeFirst();
        }
        envie = null;
        lieu = null;
        regard = null;
        animal = null;
        reaction = -1;
        pnj.setPose(Pose.STANDING);
        pnj.setSprinting(false);
        // Pas d'arrêt de la marche ici : l'envie ou l'ordre suivant prend le relais en mouvement
    }

    /** Observe ce que fait le joueur : sa direction de marche et s'il travaille. */
    private void suivreJoueur(ServerPlayer sp) {
        if (pnj.tickCount - derniereMesure >= 10) {
            derniereMesure = pnj.tickCount;
            Vec3 ici = sp.position();
            Vec3 pas = ici.subtract(joueurAvant);
            marcheJoueur = pas.lengthSqr() < 100.0 ? new Vec3(pas.x, 0, pas.z) : Vec3.ZERO;
            joueurAvant = ici;
        }
    }

    private boolean joueurMarche() {
        return marcheJoueur.lengthSqr() > 1.0;
    }

    private void reagir() {
        boolean travaille = joueur.swinging;
        if (reaction < 0) {
            Envie nouvelle = null;
            if (travaille && !joueurTravaillait && envie != Envie.VOIR_TRAVAIL
                    && pnj.distanceToSqr(joueur) < 12 * 12 && pnj.getRandom().nextFloat() < 0.35F) {
                nouvelle = Envie.VOIR_TRAVAIL;
            }
            if (nouvelle != null) {
                prochaine = nouvelle;
                reaction = 8 + pnj.getRandom().nextInt(20); // 0,4 à 1,4 s, comme une personne
            }
        } else if (reaction-- == 0) {
            duree = 0;
        }
        joueurTravaillait = travaille;
    }

    // ---------- Choix ----------

    private boolean choisir(Envie imposee) {
        prochaine = null;
        double d = Math.sqrt(pnj.distanceToSqr(joueur));
        if (imposee != null && preparer(imposee)) return true;

        List<Envie> choix = new ArrayList<>();
        List<Double> poids = new ArrayList<>();
        for (Envie e : Envie.values()) {
            double w = poidsDe(e, d);
            if (dernieres.contains(e)) w *= 0.12;
            if (w > 0) {
                choix.add(e);
                poids.add(w);
            }
        }
        while (!choix.isEmpty()) {
            double total = 0;
            for (double w : poids) total += w;
            double tirage = pnj.getRandom().nextDouble() * total;
            int i = 0;
            while (i < choix.size() - 1 && tirage >= poids.get(i)) tirage -= poids.get(i++);
            if (preparer(choix.get(i))) return true;
            choix.remove(i);
            poids.remove(i);
        }
        return false;
    }

    private double poidsDe(Envie e, double d) {
        boolean marche = joueurMarche();
        NpcEntity.Emotion humeur = pnj.humeur(); // choisie par son IA
        boolean curieuse = humeur == NpcEntity.Emotion.CURIOSITE || humeur == NpcEntity.Emotion.ENNUI;
        boolean amoureuse = humeur == NpcEntity.Emotion.AFFECTION || humeur == NpcEntity.Emotion.INQUIETUDE;
        return switch (e) {
            case RATTRAPER -> d > 9 ? (amoureuse ? 4 : 2) : 0;
            case DEVANCER -> marche && d < 12 ? 3 : 0;
            case VOIR_TRAVAIL -> joueur.swinging && d < 12 ? 3 : 0;
            case ANIMAL -> marche ? 0.5 : (curieuse ? 3 : 1.5);
            case FLEUR -> marche ? 0.8 : 2;
            case EAU -> marche ? 0 : (curieuse ? 1.5 : 0.8);
            case HAUTEUR -> marche ? 0 : (curieuse ? 1.5 : 0.8);
            case DANS_LE_DOS -> !marche && d > 3 && d < 12 ? (amoureuse ? 2 : 0.7) : 0;
            case FLANER -> marche ? 0.5 : 2;
        };
    }

    /** Vérifie que l'envie est possible dans le monde réel, puis se met en route. */
    private boolean preparer(Envie e) {
        BlockPos cible = null;
        Vec3 vue = null;
        Animal bete = null;
        double vitesse = 1.0;
        int arret = 1;
        String quoi;
        switch (e) {
            case RATTRAPER -> {
                cible = joueur.blockPosition();
                arret = 2;
                quoi = "rejoint le joueur";
            }
            case DEVANCER -> {
                Vec3 devant = joueur.position().add(marcheJoueur.normalize().scale(7 + pnj.getRandom().nextInt(4)));
                cible = sol(BlockPos.containing(devant));
                quoi = "part devant le joueur et l'attend";
            }
            case VOIR_TRAVAIL -> {
                HitResult vise = joueur.pick(5.0, 1.0F, false);
                if (!(vise instanceof BlockHitResult bloc) || vise.getType() != HitResult.Type.BLOCK) return false;
                vue = Vec3.atCenterOf(bloc.getBlockPos());
                Vec3 cote = joueur.getViewVector(1.0F).multiply(1, 0, 1).normalize()
                        .yRot(pnj.getRandom().nextBoolean() ? 1.5708F : -1.5708F).scale(2.2);
                cible = sol(BlockPos.containing(joueur.position().add(cote)));
                quoi = "regarde de près ce que le joueur casse";
            }
            case ANIMAL -> {
                List<Animal> betes = pnj.level().getEntitiesOfClass(Animal.class,
                        pnj.getBoundingBox().inflate(14, 4, 14),
                        a -> a.isAlive() && a.distanceToSqr(joueur) < 20 * 20 && pnj.hasLineOfSight(a));
                if (betes.isEmpty()) return false;
                bete = betes.get(pnj.getRandom().nextInt(betes.size()));
                cible = bete.blockPosition();
                arret = 2;
                quoi = "va voir un animal : " + bete.getName().getString();
            }
            case FLEUR -> {
                cible = pnj.fleurProche(14);
                if (cible == null || cible.distSqr(joueur.blockPosition()) > 18 * 18) return false;
                vue = Vec3.atCenterOf(cible);
                arret = 0;
                quoi = "a repéré une fleur et va la voir";
            }
            case EAU -> {
                cible = pnj.riveProche(16);
                if (cible == null || cible.distSqr(joueur.blockPosition()) > 20 * 20) return false;
                BlockPos ecart = cible.subtract(pnj.blockPosition());
                vue = Vec3.atCenterOf(cible.offset(ecart.getX() / 2, -1, ecart.getZ() / 2));
                quoi = "va regarder l'eau";
            }
            case HAUTEUR -> {
                BlockPos haut = null;
                for (int i = 0; i < 16; i++) {
                    BlockPos p = sol(joueur.blockPosition().offset(
                            pnj.getRandom().nextInt(21) - 10, 0, pnj.getRandom().nextInt(21) - 10));
                    if (p != null && p.getY() >= pnj.getBlockY() + 2 && (haut == null || p.getY() > haut.getY())) haut = p;
                }
                if (haut == null) return false;
                cible = haut;
                float angle = pnj.getRandom().nextFloat() * 6.283F;
                vue = Vec3.atCenterOf(haut).add(Math.cos(angle) * 20, -2, Math.sin(angle) * 20);
                quoi = "monte sur une butte pour regarder au loin";
            }
            case DANS_LE_DOS -> {
                Vec3 dos = joueur.getViewVector(1.0F).multiply(1, 0, 1).normalize().scale(-1.6);
                cible = sol(BlockPos.containing(joueur.position().add(dos)));
                arret = 0;
                vitesse = 0.55;
                quoi = "s'approche sans bruit dans le dos du joueur";
            }
            case FLANER -> {
                cible = pointDeBalade(d());
                quoi = "se promène et regarde les environs";
            }
            default -> {
                return false;
            }
        }
        if (cible == null || !pnj.marcherVers(cible, vitesse, arret)) return false;
        envie = e;
        lieu = cible;
        regard = vue;
        animal = bete;
        surPlace = 0;
        reaction = -1;
        duree = 300;
        pnj.noterActivite(quoi);
        if (e == Envie.DANS_LE_DOS) pnj.setPose(Pose.CROUCHING);
        return true;
    }

    private BlockPos sol(BlockPos pres) {
        BlockPos p = pnj.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pres);
        if (Math.abs(p.getY() - pres.getY()) > 8 || !pnj.solSur(p)) return null;
        return p;
    }

    private double d() {
        return Math.sqrt(pnj.distanceToSqr(joueur));
    }

    /** Un point plutôt devant elle, pour éviter les demi-tours secs. */
    private BlockPos pointDeBalade(double distanceJoueur) {
        for (int i = 0; i < 12; i++) {
            double ecart = i < 6 ? 1.2 : 3.14; // d'abord devant, puis n'importe où
            double angle = Math.toRadians(pnj.getYRot() + 90.0F) + (pnj.getRandom().nextDouble() * 2 - 1) * ecart;
            int pas = 5 + pnj.getRandom().nextInt(8);
            BlockPos p = sol(pnj.blockPosition().offset(
                    (int) Math.round(Math.cos(angle) * pas), 0, (int) Math.round(Math.sin(angle) * pas)));
            if (p != null && (distanceJoueur > 18 || p.distSqr(joueur.blockPosition()) < 18 * 18)) return p;
        }
        return null;
    }

    /** Sur place, un vrai joueur ne reste pas en statue : il se replace d'un bloc ou deux. */
    private void petitPas() {
        if (surPlace < prochainPas) return;
        prochainPas = surPlace + 18 + pnj.getRandom().nextInt(22);
        BlockPos p = sol(pnj.blockPosition().offset(
                pnj.getRandom().nextInt(5) - 2, 0, pnj.getRandom().nextInt(5) - 2));
        if (p != null) pnj.marcherVers(p, 0.7, 0);
    }

    // ---------- Action ----------

    @Override
    public void tick() {
        duree--;
        suivreJoueur(joueur);
        reagir();
        if (duree <= 0) return;
        boolean arrivee = pnj.getNavigation().isDone();

        if (!arrivee) {
            if (envie == Envie.RATTRAPER) {
                pnj.setSprinting(pnj.distanceToSqr(joueur) > 12 * 12);
                if (pnj.tickCount % 12 == 0) pnj.getNavigation().moveTo(joueur, 1.0);
                if (pnj.distanceToSqr(joueur) < 3.5 * 3.5) {
                    pnj.getNavigation().stop();
                    pnj.setSprinting(false);
                }
            }
            // En marchant, elle regarde parfois ce qui l'intéresse au lieu de fixer ses pieds
            if (animal != null && animal.isAlive()) regarder(animal.getEyePosition());
            else if (envie == Envie.DEVANCER && pnj.tickCount % 60 < 12) regarder(joueur.getEyePosition());
            return;
        }

        if (surPlace++ == 0) {
            pnj.setSprinting(false);
            prochainPas = 12 + pnj.getRandom().nextInt(16);
            duree = switch (envie) {
                case RATTRAPER -> 5 + pnj.getRandom().nextInt(12);
                case DEVANCER -> 40 + pnj.getRandom().nextInt(30);
                case VOIR_TRAVAIL -> 40 + pnj.getRandom().nextInt(50);
                case DANS_LE_DOS -> 20 + pnj.getRandom().nextInt(20);
                case FLEUR -> 22;
                case FLANER -> 1 + pnj.getRandom().nextInt(10);
                default -> 25 + pnj.getRandom().nextInt(35);
            };
            if (envie == Envie.DANS_LE_DOS) pnj.setPose(Pose.STANDING);
        }
        if (envie == Envie.DEVANCER || envie == Envie.VOIR_TRAVAIL || envie == Envie.EAU || envie == Envie.HAUTEUR) {
            petitPas();
        }

        if (animal != null) {
            if (!animal.isAlive()) {
                duree = 0;
            } else {
                regarder(animal.getEyePosition());
                if (surPlace == 12 && pnj.getRandom().nextBoolean()) pnj.setPose(Pose.CROUCHING);
                if (surPlace > 12 && pnj.distanceToSqr(animal) > 16 && pnj.tickCount % 15 == 0) {
                    pnj.setPose(Pose.STANDING);
                    pnj.getNavigation().moveTo(animal, 1.0);
                }
            }
        } else if (envie == Envie.FLEUR) {
            regarder(regard);
            if (surPlace == 14) pnj.cueillir(lieu);
        } else if (envie == Envie.DEVANCER) {
            regarder(joueur.getEyePosition());
            if (pnj.distanceToSqr(joueur) < 9) duree = Math.min(duree, 15);
        } else if (regard != null) {
            // Le regard reste sur la chose, avec un coup d'œil au joueur de temps en temps
            regarder(surPlace % 70 > 52 ? joueur.getEyePosition() : regard);
        } else {
            regarder(joueur.getEyePosition());
        }
    }

    private void regarder(Vec3 v) {
        pnj.getLookControl().setLookAt(v.x, v.y, v.z, 30.0F, 30.0F);
    }
}
