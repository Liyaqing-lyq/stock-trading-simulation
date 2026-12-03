package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.node.ObjectNode;

/** 董事亲自登记参与或回避，以及其任命会议内可确认的席位手续。 */
final class BoardDecisionAttendance {
    private BoardDecisionAttendance() { }

    record Args(String companyPartyId, String meetingId, Boolean recused) { }

    static void append(ObjectNode row, BoardModel.Charter charter, BoardModel.Meeting meeting, String ownSeat) {
        if (meeting.topic() != BoardModel.Topic.MANAGER_APPOINTMENT || meeting.status() != BoardModel.MeetingStatus.CONVENED
                || meeting.appointmentProposal() != null) return;
        boolean participant = meeting.convenerSeatId().equals(ownSeat) || meeting.attendeeSeatIds().contains(ownSeat);
        var seats = row.putArray("appointmentCandidateAttendance");
        for (var seat : charter.seats()) {
            String status = "UNKNOWN_TO_THIS_SEAT";
            if (participant || seat.seatId().equals(ownSeat)) {
                if (meeting.recusedSeatIds().contains(seat.seatId())) status = "RECUSED";
                else if (meeting.attendeeSeatIds().contains(seat.seatId())) status = "ATTENDED_NEEDS_SELF_RECUSAL";
                else status = "NOT_ATTENDED";
            }
            seats.addObject().put("personPartyId", seat.partyId()).put("seatId", seat.seatId()).put("status", status);
        }
    }
}
