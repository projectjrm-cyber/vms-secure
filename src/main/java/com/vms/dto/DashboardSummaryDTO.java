package com.vms.dto;

public class DashboardSummaryDTO {

    private long totalVisitors;
    private long pending;
    private long approved;
    private long rejected;
    private long checkedOut;
    private long meetPa;

    // Getters and Setters

    public long getTotalVisitors() { return totalVisitors; }
    public void setTotalVisitors(long totalVisitors) { this.totalVisitors = totalVisitors; }

    public long getPending() { return pending; }
    public void setPending(long pending) { this.pending = pending; }

    public long getApproved() { return approved; }
    public void setApproved(long approved) { this.approved = approved; }

    public long getRejected() { return rejected; }
    public void setRejected(long rejected) { this.rejected = rejected; }

    public long getCheckedOut() { return checkedOut; }
    public void setCheckedOut(long checkedOut) { this.checkedOut = checkedOut; }

    public long getMeetPa() { return meetPa; }
    public void setMeetPa(long meetPa) { this.meetPa = meetPa; }
}
