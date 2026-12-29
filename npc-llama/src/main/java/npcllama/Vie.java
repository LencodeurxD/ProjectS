package npcllama;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

/** Ce que les PNJ voient du jeu, et ce qui leur donne envie de parler ou de bouger. */
public final class Vie {
    private static final class Suivi {
        float vie = 20;
        int diamants = -1;
        boolean nuit;
        boolean pluie;
        boolean accroupi;
        int accroupissements;
        long dernierAccroupi;
        long dernierEvenement;
        long dernierCoup;
        int monstres;
        long dernierMonstre;
        long prochaineInitiative;
        int initiativesSansReponse;
    }

    private static final Map<UUID, Suivi> SUIVIS = new HashMap<>();

    public static void enregistrer() {
        PlayerBlockBreakEvents.AFTER.register((monde, joueur, pos, etat, entite) -> {
            if (joueur instanceof ServerPlayer j) {
                Temoin.casse(j.getUUID(), etat.getBlock().getName().getString());
                for (NpcEntity n : j.serverLevel().getEntitiesOfClass(NpcEntity.class, j.getBoundingBox().inflate(16),
                        x -> x.esprit != null && x.hasLineOfSight(j))) {
                    n.esprit.apprentissage.regarder(j, pos, etat);
                }
            }
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((mort, source) -> {
            if (!Reglages.config.reactions_evenements) {
                return;
            }
            if (mort instanceof ServerPlayer j) {
                String quoi = source.getLocalizedDeathMessage(j).getString() + ".";
                reagir(j, quoi, false, 32);
            } else if (source.getEntity() instanceof ServerPlayer j && mort instanceof Enemy) {
                Suivi s = suivi(j);
                long maintenant = System.currentTimeMillis();
                s.monstres = maintenant - s.dernierMonstre < 20_000L ? s.monstres + 1 : 1;
                s.dernierMonstre = maintenant;
                if (mort.getMaxHealth() >= 80) {
                    reagir(j, nom(j) + " vient de tuer " + mort.getName().getString() + " !", false, 32);
                } else if (s.monstres == 4) {
                    reagirAvecPause(j, nom(j) + " vient d'enchaîner 4 monstres.", true);
                }
            }
        });
        AttackEntityCallback.EVENT.register((joueur, monde, main, cible, touche) -> {
            if (joueur instanceof ServerPlayer j && cible instanceof NpcEntity pnj) {
                Suivi s = suivi(j);
                long maintenant = System.currentTimeMillis();
                if (maintenant - s.dernierCoup > 8_000L) {
                    s.dernierCoup = maintenant;
                    pnj.getLookControl().setLookAt(j, 30.0F, 30.0F);
                    pnj.faire(NpcEntity.Geste.FRAPPER);
                    if (pnj.getPerso().equals("femme")) pnj.esprit.vivre(nom(j) + " t'a donné un coup.", 7);
                    if (Reglages.config.reactions_evenements) {
                        Cerveau.evenementUrgent(j.server, j, pnj, nom(j) + " vient de te donner un coup.",
                                nom(j) + " vient de te taper.", false);
                    }
                }
            }
            return InteractionResult.PASS;
        });
    }

    /** Le joueur a parlé : les PNJ peuvent de nouveau lancer des sujets. */
    static void joueurAParle(ServerPlayer j) {
        Suivi s = suivi(j);
        s.initiativesSansReponse = 0;
        s.prochaineInitiative = prochaine(System.currentTimeMillis());
    }

    static void tick(MinecraftServer serveur) {
        long maintenant = System.currentTimeMillis();
        for (ServerPlayer j : serveur.getPlayerList().getPlayers()) {
            Suivi s = suivi(j);
            saluerAccroupi(j, s, maintenant);
            if (serveur.getTickCount() % 20 != 0 || !j.isAlive()) {
                continue;
            }
            float vie = j.getHealth();
            long heure = j.serverLevel().getDayTime() % 24000;
            boolean nuit = j.serverLevel().dimension() == Level.OVERWORLD && heure > 13000 && heure < 23000;
            boolean pluie = j.serverLevel().isRaining();
            int diamants = j.getInventory().countItem(Items.DIAMOND);
            if (Reglages.config.reactions_evenements && s.diamants >= 0) { // pas au tout premier regard
                if (vie <= 6 && s.vie > 6) {
                    reagirUrgent(j, nom(j) + " n'a presque plus de vie.", false, 16);
                } else if (diamants > s.diamants && s.diamants == 0) {
                    reagirAvecPause(j, nom(j) + " vient de mettre la main sur des diamants.", false);
                } else if (nuit && !s.nuit) {
                    reagirAvecPause(j, "La nuit tombe.", true);
                } else if (pluie && !s.pluie) {
                    reagirAvecPause(j, "Il commence à pleuvoir.", true);
                }
            }
            s.vie = vie;
            s.nuit = nuit;
            s.pluie = pluie;
            s.diamants = diamants;
            initiative(serveur, j, s, maintenant);
        }
    }

    /** Un long silence : quelqu'un lance un sujet. Deux fois sans réponse, puis ils te laissent tranquille. */
    private static void initiative(MinecraftServer serveur, ServerPlayer j, Suivi s, long maintenant) {
        if (Reglages.config.initiative_secondes <= 0) {
            return;
        }
        if (s.prochaineInitiative == 0) {
            s.prochaineInitiative = prochaine(maintenant);
        }
        if (maintenant < s.prochaineInitiative || s.initiativesSansReponse >= 1
                || maintenant - Cerveau.derniereActivite() < 90_000L) {
            return;
        }
        s.prochaineInitiative = prochaine(maintenant);
        NpcEntity pnj = choisir(j, Reglages.config.distance_ecoute);
        if (pnj == null) {
            List<NpcEntity> tous = Cerveau.tousLesPnj();
            if (!tous.isEmpty()) pnj = tous.get(0);
        }
        if (pnj != null && Cerveau.evenement(serveur, j, pnj, null,
                "Personne n'a parlé depuis un moment. Lance toi-même quelque chose de nouveau : une question sincère, "
                        + "une idée à faire ensemble, une remarque sur ce que tu vois ou un souvenir.", true)) {
            s.initiativesSansReponse++;
        }
    }

    private static long prochaine(long maintenant) {
        return maintenant + (long) (Reglages.config.initiative_secondes * 1000 * (0.7 + Math.random() * 0.8));
    }

    /** S'accroupir trois fois de suite devant quelqu'un, c'est dire salut : ils répondent pareil. */
    private static void saluerAccroupi(ServerPlayer j, Suivi s, long maintenant) {
        boolean accroupi = j.isShiftKeyDown();
        if (accroupi && !s.accroupi) {
            s.accroupissements = maintenant - s.dernierAccroupi < 700 ? s.accroupissements + 1 : 1;
            s.dernierAccroupi = maintenant;
            if (s.accroupissements == 3) {
                for (NpcEntity n : autour(j, 6)) {
                    n.getLookControl().setLookAt(j, 30.0F, 30.0F);
                    n.faire(NpcEntity.Geste.SALUER);
                }
            }
        }
        s.accroupi = accroupi;
    }

    private static void reagirAvecPause(ServerPlayer j, String quoi, boolean peutSeTaire) {
        if (System.currentTimeMillis() - suivi(j).dernierEvenement > 30_000L) {
            reagir(j, quoi, peutSeTaire, 16);
        }
    }

    private static void reagir(ServerPlayer j, String quoi, boolean peutSeTaire, double rayon) {
        NpcEntity pnj = choisir(j, rayon);
        if (pnj != null && Cerveau.evenement(j.server, j, pnj, quoi, quoi, peutSeTaire)) {
            suivi(j).dernierEvenement = System.currentTimeMillis();
        }
    }

    private static void reagirUrgent(ServerPlayer j, String quoi, boolean peutSeTaire, double rayon) {
        NpcEntity pnj = choisir(j, rayon);
        if (pnj == null) {
            List<NpcEntity> tous = Cerveau.tousLesPnj();
            if (!tous.isEmpty()) pnj = tous.get(0);
        }
        if (pnj != null && Cerveau.evenementUrgent(j.server, j, pnj, quoi, quoi, peutSeTaire)) {
            suivi(j).dernierEvenement = System.currentTimeMillis();
        }
    }

    private static List<NpcEntity> autour(ServerPlayer j, double rayon) {
        return j.serverLevel().getEntitiesOfClass(NpcEntity.class, j.getBoundingBox().inflate(rayon),
                n -> n.isAlive() && n.distanceToSqr(j) <= rayon * rayon);
    }

    /** Tire au sort un PNJ proche : les bavards ont plus de chances. */
    private static NpcEntity choisir(ServerPlayer j, double rayon) {
        List<NpcEntity> proches = autour(j, rayon);
        double total = proches.stream().mapToDouble(Vie::bavardage).sum();
        double tirage = Math.random() * total;
        for (NpcEntity n : proches) {
            tirage -= bavardage(n);
            if (tirage <= 0) {
                return n;
            }
        }
        return null;
    }

    static double bavardage(NpcEntity n) {
        Reglages.Perso p = Reglages.persos.get(n.getPerso());
        if (p != null && p.bavard != null) {
            return Math.max(0.05, Math.min(1.0, p.bavard));
        }
        return switch (n.getPerso()) {
            case "gojo", "tibo", "nico" -> 0.9;
            case "bruno", "sukuna" -> 0.3;
            case "makima", "luna" -> 0.4;
            default -> 0.6;
        };
    }

    /** Une ligne sur ce qui se passe autour, glissée à la fin de la requête. */
    static String percevoir(ServerPlayer j) {
        ServerLevel monde = j.serverLevel();
        List<String> faits = new ArrayList<>();
        if (monde.dimension() == Level.NETHER) {
            faits.add("vous êtes dans le Nether");
        } else if (monde.dimension() == Level.END) {
            faits.add("vous êtes dans l'End");
        } else {
            long heure = monde.getDayTime() % 24000;
            faits.add(heure < 12000 ? "il fait jour" : heure < 13000 ? "le soleil se couche" : "il fait nuit");
            if (monde.isRaining()) {
                faits.add(monde.isThundering() ? "il y a un orage" : "il pleut");
            }
        }
        monde.getBiome(j.blockPosition()).unwrapKey().ifPresent(k -> faits.add("biome : "
                + Component.translatable("biome." + k.location().getNamespace() + "." + k.location().getPath()).getString()));
        if (!j.getMainHandItem().isEmpty()) {
            faits.add(nom(j) + " tient : " + j.getMainHandItem().getHoverName().getString());
        }
        int coeurs = (int) Math.ceil(j.getHealth() / 2);
        if (coeurs <= 5) {
            faits.add(nom(j) + " n'a plus que " + coeurs + " cœurs");
        }
        if (j.getFoodData().getFoodLevel() <= 6) {
            faits.add(nom(j) + " a faim");
        }
        List<String> monstres = monde.getEntitiesOfClass(Mob.class, j.getBoundingBox().inflate(14),
                        m -> m.isAlive() && m instanceof Enemy)
                .stream().map(m -> m.getName().getString()).distinct().limit(3).toList();
        if (!monstres.isEmpty()) {
            faits.add("monstres proches : " + String.join(", ", monstres));
        }
        return String.join(" ; ", faits);
    }

    private static String nom(ServerPlayer j) {
        return j.getGameProfile().getName();
    }

    private static Suivi suivi(ServerPlayer j) {
        return SUIVIS.computeIfAbsent(j.getUUID(), k -> new Suivi());
    }

    static void vider() {
        SUIVIS.clear();
    }
}
