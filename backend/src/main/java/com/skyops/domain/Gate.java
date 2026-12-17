package com.skyops.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "gate")
public class Gate {
    @Id
    private Long id;
    private String code;
    private String terminal;
    @Enumerated(EnumType.STRING)
    private GateStatus status = GateStatus.ACTIVE;

    protected Gate() {}

    public Long getId() { return id; }
    public String getCode() { return code; }
    public String getTerminal() { return terminal; }
    public GateStatus getStatus() { return status; }
}
