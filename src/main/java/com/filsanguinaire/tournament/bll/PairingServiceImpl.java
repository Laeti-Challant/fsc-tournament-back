package com.filsanguinaire.tournament.bll;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.filsanguinaire.tournament.bo.Coach;
import com.filsanguinaire.tournament.bo.CoachStatus;
import com.filsanguinaire.tournament.bo.Event;
import com.filsanguinaire.tournament.bo.EventStatus;
import com.filsanguinaire.tournament.bo.Match;
import com.filsanguinaire.tournament.bo.Round;
import com.filsanguinaire.tournament.dal.CoachRepository;
import com.filsanguinaire.tournament.dal.EventRepository;
import com.filsanguinaire.tournament.dal.MatchRepository;
import com.filsanguinaire.tournament.dal.RoundRepository;
import com.filsanguinaire.tournament.dto.match.MatchDTO;
import com.filsanguinaire.tournament.dto.ranking.ScoreDTO;
import com.filsanguinaire.tournament.exceptions.EventNotFoundException;
import com.filsanguinaire.tournament.exceptions.PairingException;
import com.filsanguinaire.tournament.exceptions.RoundNotFoundException;
import com.filsanguinaire.tournament.exceptions.TournamentNotEditableException;
import com.filsanguinaire.tournament.mapper.CoachMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class PairingServiceImpl implements IPairingService {

	private final RoundRepository roundRepository;
    private final MatchRepository matchRepository;
    private final CoachRepository coachRepository;
    private final EventRepository eventRepository;
    private final IRankingService rankingService;
    private final CoachMapper coachMapper;
    
	@Override
	@Transactional
	public List<MatchDTO> generatePairings(Long eventId, Long roundId) {
		// 1. Vérifie que le round appartient à l'event et que l'event a le bon statut
        Round round = roundRepository.findByIdAndEventId(roundId, eventId)
                .orElseThrow(() -> new RoundNotFoundException(roundId, eventId));
        
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new EventNotFoundException(eventId));

        switch (round.getPairingType()) {
        		case RANDOM -> {
        			if (event.getStatus() == EventStatus.IN_PROGRESS
                    || event.getStatus() == EventStatus.FINISHED) {
                        throw new TournamentNotEditableException();
        			}
        		}
               
        		case SWISS -> {}
        }

        // 2. Tous les coaches validés de l'event (substitutes inclus)
        List<Coach> allCoaches = coachRepository
                .findByEventIdAndStatus(eventId, CoachStatus.VALIDATED);

        // 3. Coaches déjà appariés dans ce round (les défis pré-créés)
        List<Match> existingMatches = matchRepository.findByRoundId(roundId);
        Set<Long> alreadyPairedIds = new HashSet<>();
        existingMatches.forEach(m -> {
        	alreadyPairedIds.add(m.getCoach1().getId());
        	alreadyPairedIds.add(m.getCoach2().getId());
        });

        // 4. Coaches restants à apparier
        List<Coach> remaining = allCoaches.stream()
                .filter(c -> !alreadyPairedIds.contains(c.getId()))
                .collect(Collectors.toList());

        // 5. Nombre impair = impossible d'apparier
        if (remaining.size() % 2 != 0) {
            throw new PairingException(
                "Nombre impair de coaches à apparier (" + remaining.size() + "). "
                + "Veuillez ajouter un remplaçant avant de générer les appariements.");
        }

        // 6. Génération selon le type d'appariement
        List<Match> newMatches = switch (round.getPairingType()) {
            case RANDOM -> generateRandom(remaining, round);
            // TODO : mettre en place l'appariement suisse (feature 9)
            case SWISS  -> generateSwiss(remaining, round, eventId);
        };

        // 7. Sauvegarde des nouveaux matches
        matchRepository.saveAll(newMatches);

        // 8. Retourne tous les matches du round (défis + nouveaux)
        return matchRepository.findByRoundId(roundId)
                .stream()
                .map(this::toDTO)
                .toList();
	}

	private List<Match> generateRandom(List<Coach> coaches, Round round) {
        List<Coach> shuffled = new ArrayList<>(coaches);
        Collections.shuffle(shuffled);

        List<Match> matches = new ArrayList<>();
        for (int i = 0; i < shuffled.size(); i += 2) {
            matches.add(Match.builder()
                    .round(round)
                    .coach1(shuffled.get(i))
                    .coach2(shuffled.get(i + 1))
                    .build());
        }
        return matches;
    }
	
	private List<Match> generateSwiss(List<Coach> coaches, Round round, Long eventId) {
		List<ScoreDTO> ranking = rankingService.getRankings(eventId).getGeneralRanking();

		List<Match> matches = new ArrayList<>();
		
		Map<Long, Coach> mapCoaches = coaches.stream().collect(Collectors.toMap(c -> c.getId(), c -> c));
		List<Coach> rankedCoaches = new ArrayList<>();
		
		for (ScoreDTO score : ranking) {
			if (mapCoaches.containsKey(score.getCoachId())) {
				rankedCoaches.add(mapCoaches.get(score.getCoachId()));
			}
		}
		while (!rankedCoaches.isEmpty()) {
			Coach coach1 = rankedCoaches.getFirst();
			rankedCoaches.removeFirst();
			Coach coach2 = rankedCoaches.stream()
										.filter(c -> !matchRepository.haveAlreadyPlayed(eventId, coach1.getId(), c.getId()))
										.findFirst()
										.orElseThrow();
			rankedCoaches.remove(rankedCoaches.indexOf(coach2));
			
			matches.add(Match.builder()
					.round(round)
					.coach1(coach1)
					.coach2(coach2)
					.build());
		}
		return matches;
	}

    private MatchDTO toDTO(Match match) {
        return MatchDTO.builder()
                .id(match.getId())
                .status(match.getStatus())
                .coach1(coachMapper.toSummaryDTO(match.getCoach1()))
                .coach2(coachMapper.toSummaryDTO(match.getCoach2()))
                .build();
    }
}
